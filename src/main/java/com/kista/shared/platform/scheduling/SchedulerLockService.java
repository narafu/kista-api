package com.kista.shared.platform.scheduling;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;

@Slf4j
@Component
public class SchedulerLockService {

    // 스키마 한정 테이블 이름만 허용 — SQL에 포매팅되므로 식별자 형식을 강제한다
    private static final Pattern QUALIFIED_TABLE = Pattern.compile("^[a-z_]+\\.[a-z_]+$");

    private final JdbcTemplate jdbcTemplate;
    private final String ownerId = buildOwnerId();
    private final String acquireSql; // tryAcquire용 — 만료된 락만 덮어쓴다
    private final String forceAcquireSql; // takeOver용 — 다른 owner 락도 덮어쓴다
    private final String markFinishedSql; // 완료 시각 기록
    private final String releaseSql; // 락 즉시 해제
    private final String isLockedSql; // 락 보유 여부 읽기

    // 락 테이블은 프로세스별 스키마가 다르다(root public, trading-core trading) — 한 풀로 합쳐도 구분되도록 프로퍼티로 받는다
    public SchedulerLockService(JdbcTemplate jdbcTemplate, @Value("${kista.scheduler-lock.table}") String table) {
        if (!QUALIFIED_TABLE.matcher(table).matches()) {
            throw new IllegalStateException("스케쥴러 락 테이블 이름은 schema.table 형식이어야 합니다.");
        }
        this.jdbcTemplate = jdbcTemplate;
        String upsert = """
                INSERT INTO %s AS l (name, lock_until, locked_at, locked_by, finished_at)
                VALUES (?, now() + (? * interval '1 millisecond'), now(), ?, NULL)
                ON CONFLICT (name) DO UPDATE
                   SET lock_until = EXCLUDED.lock_until,
                       locked_at = EXCLUDED.locked_at,
                       locked_by = EXCLUDED.locked_by,
                       finished_at = NULL
                 WHERE l.lock_until <= now()%s
                RETURNING name
                """;
        this.acquireSql = upsert.formatted(table, "");
        this.forceAcquireSql = upsert.formatted(table, "\n                    OR l.locked_by <> EXCLUDED.locked_by");
        this.markFinishedSql = """
                UPDATE %s
                   SET finished_at = now()
                 WHERE name = ?
                   AND locked_by = ?
                """.formatted(table);
        this.releaseSql = """
                UPDATE %s
                   SET lock_until = now()
                 WHERE name = ?
                   AND locked_by = ?
                """.formatted(table);
        this.isLockedSql = "SELECT EXISTS (SELECT 1 FROM %s WHERE name = ? AND lock_until > now())".formatted(table);
    }

    public boolean tryRun(String lockName, Duration lockAtMostFor, LockedTask task) throws InterruptedException {
        return tryRunJob(lockName, lockAtMostFor, asJob(task));
    }

    // 예외를 삼키고 성공 여부를 돌려주는 작업(SchedulerJobRunner.run(name, Runnable))용 — false면 실패로 보고 락을 즉시 푼다.
    // tryRun에 그대로 넘기면 예외가 없어 성공으로 보고 TTL 동안 락을 쥐어, 실패 직후 수동 재실행이 막혔다.
    // 반환: 락을 얻어 실행했으면 true(작업 성패와 무관), 락을 못 얻었으면 false — 수동 실행은 false일 때 건너뜀을 알린다
    public boolean tryRunJob(String lockName, Duration lockAtMostFor, LockedJob job) throws InterruptedException {
        if (!tryAcquire(lockName, lockAtMostFor)) {
            log.info("[{}] 스케쥴러 락 획득 실패 — 다른 인스턴스가 실행 중", lockName);
            return false;
        }
        runAcquired(lockName, job);
        return true;
    }

    // 재기동 재개 전용 — 죽은 이전 프로세스가 남긴 미만료 락을 인수해 실행한다.
    // 단일 인스턴스·비겹침 배포 전제에서만 안전. 자기 프로세스가 쥔 락(기동 직후 cron 선발화)은 인수하지 않는다
    public boolean takeOver(String lockName, Duration lockAtMostFor, LockedTask task) throws InterruptedException {
        return takeOverJob(lockName, lockAtMostFor, asJob(task));
    }

    // takeOver와 같되 작업이 false를 돌려주면 실패로 보고 락을 즉시 푼다 — 반환은 tryRunJob과 같다(인수했으면 true)
    public boolean takeOverJob(String lockName, Duration lockAtMostFor, LockedJob job) throws InterruptedException {
        if (!forceAcquire(lockName, lockAtMostFor)) {
            log.info("[{}] 락 인수 생략 — 이 프로세스가 이미 실행 중", lockName);
            return false;
        }
        log.warn("[{}] 이전 프로세스 락 인수 — 재개 실행", lockName);
        runAcquired(lockName, job);
        return true;
    }

    // 지금 누군가(이 프로세스 포함) 락을 쥐고 있는지 — 안내용 읽기다. 실행 여부는 tryRun 계열의 획득 결과로만 정한다
    public boolean isLocked(String lockName) {
        return Boolean.TRUE.equals(jdbcTemplate.queryForObject(isLockedSql, Boolean.class, lockName));
    }

    // 작업 성공 시 락을 lockAtMostFor 동안 유지 — 즉시 해제하면 스케쥴링 지터로 다른 인스턴스가 순차 획득 가능
    // 작업 실패(예외 또는 false 반환) 시에만 즉시 해제해 재시도할 수 있도록 허용
    private void runAcquired(String lockName, LockedJob job) throws InterruptedException {
        boolean completed = false;
        try {
            completed = job.run();
            if (completed) {
                markFinished(lockName);
            }
        } finally {
            if (!completed) {
                release(lockName);
            }
        }
    }

    private static LockedJob asJob(LockedTask task) {
        return () -> {
            task.run();
            return true;
        };
    }

    // 획득 시 finished_at을 비워 "실행 중"으로 표시(운영 진단용 — 이를 읽던 배포 가드는 폐지됐다)
    // 시각은 Clock 빈이 아니라 DB 서버 now() — 인스턴스 간 시계 편차와 무관하게 만료를 판정한다
    private boolean tryAcquire(String lockName, Duration lockAtMostFor) {
        List<String> rows = jdbcTemplate.queryForList(acquireSql, String.class, lockName, lockAtMostFor.toMillis(), ownerId);
        return !rows.isEmpty();
    }

    // tryAcquire와 같되 만료 전이라도 다른 owner 락이면 덮어쓴다
    private boolean forceAcquire(String lockName, Duration lockAtMostFor) {
        List<String> rows = jdbcTemplate.queryForList(forceAcquireSql, String.class, lockName, lockAtMostFor.toMillis(), ownerId);
        return !rows.isEmpty();
    }

    // 성공 완료 시각 기록 — 락 자체는 TTL까지 유지(중복 실행 방지)하고 완료 사실만 남긴다.
    // 기록 실패가 이미 끝난 배치를 실패로 보이게 하면 안 되므로 경고만 남긴다(finished_at은 운영 진단용일 뿐)
    private void markFinished(String lockName) {
        try {
            jdbcTemplate.update(markFinishedSql, lockName, ownerId);
        } catch (RuntimeException e) {
            log.warn("[{}] 스케쥴러 완료 시각 기록 실패 — 배치는 정상 완료", lockName, e);
        }
    }

    // 이 프로세스가 쥔 락만 즉시 해제한다(locked_by 조건) — 멱등 작업이 성공 후에도 락을 풀 때 쓴다
    // 해제 실패가 끝난 작업을 실패로 보이게 하거나 작업 예외를 가리면 안 되므로 경고만 남긴다(락은 TTL에 만료된다)
    public void release(String lockName) {
        try {
            jdbcTemplate.update(releaseSql, lockName, ownerId);
        } catch (RuntimeException e) {
            log.warn("[{}] 스케쥴러 락 해제 실패 — TTL 만료에 맡김: {}", lockName, e.getMessage());
        }
    }

    // 프로세스 실행마다 고유 — docker restart처럼 hostname·pid가 같은 재기동도 이전 프로세스와 구분돼야 takeOver가 성립
    private static String buildOwnerId() {
        String suffix = UUID.randomUUID().toString().substring(0, 8);
        try {
            return InetAddress.getLocalHost().getHostName() + "-" + ManagementFactory.getRuntimeMXBean().getName() + "-" + suffix;
        } catch (Exception _) {
            return UUID.randomUUID().toString();
        }
    }

    @FunctionalInterface
    public interface LockedTask {
        void run() throws InterruptedException;
    }

    // 성공 여부를 돌려주는 작업 — false면 실패로 보고 락을 푼다
    @FunctionalInterface
    public interface LockedJob {
        boolean run() throws InterruptedException;
    }
}
