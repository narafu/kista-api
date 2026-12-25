package com.kista.shared.platform.scheduling;

import com.kista.shared.support.DataJpaTestBase;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;

// takeOver: 다른 owner의 미만료 락은 인수, 자기 owner 락은 인수 거부 (기동 직후 cron과의 이중 실행 방지)
@Import(SchedulerLockService.class)
@Execution(ExecutionMode.SAME_THREAD)
class SchedulerLockServiceDbTest extends DataJpaTestBase {

    private static final String LOCK = "test-takeover-lock";

    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired SchedulerLockService lockService;

    @Test
    void takeOver_foreignUnexpiredLock_runsAndMarksFinished() throws InterruptedException {
        // 죽은 이전 프로세스가 남긴 미만료·미완료 락
        jdbcTemplate.update("""
                INSERT INTO trading.scheduler_locks (name, lock_until, locked_at, locked_by, finished_at)
                VALUES (?, now() + interval '2 hours', now(), 'dead-host-1@dead', NULL)
                """, LOCK);
        AtomicBoolean ran = new AtomicBoolean();

        boolean result = lockService.takeOver(LOCK, Duration.ofHours(3), () -> ran.set(true));

        assertThat(result).isTrue();
        assertThat(ran).isTrue();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT finished_at IS NOT NULL FROM trading.scheduler_locks WHERE name = ?", Boolean.class, LOCK)).isTrue();
    }

    @Test
    void isLocked_만료_전에만_true다() throws InterruptedException {
        String lock = "test-is-locked";
        assertThat(lockService.isLocked(lock)).isFalse(); // 행 없음

        lockService.tryRun(lock, Duration.ofMinutes(30), () -> assertThat(lockService.isLocked(lock)).isTrue());
        assertThat(lockService.isLocked(lock)).isTrue(); // 성공한 실행의 락은 TTL까지 남는다

        jdbcTemplate.update("UPDATE trading.scheduler_locks SET lock_until = now() WHERE name = ?", lock);
        assertThat(lockService.isLocked(lock)).isFalse();
    }

    @Test
    void takeOver_ownLockHeld_skips() throws InterruptedException {
        AtomicBoolean innerRan = new AtomicBoolean();
        // 같은 프로세스가 cron(tryRun)으로 이미 실행 중인 상황
        lockService.tryRun(LOCK, Duration.ofHours(3), () -> {
            boolean result = lockService.takeOver(LOCK, Duration.ofHours(3), () -> innerRan.set(true));
            assertThat(result).isFalse();
        });

        assertThat(innerRan).isFalse();
    }

    @Test
    void tryRunJob_작업이_false면_락을_바로_풀어_재시도할_수_있다() throws InterruptedException {
        String lock = "test-run-job-failed";
        var runner = new SchedulerJobRunner(event -> { });

        boolean acquired = lockService.tryRunJob(lock, Duration.ofMinutes(30),
                () -> runner.run("KB Land 수집", () -> { throw new IllegalStateException("KB Land API 오류"); }));

        assertThat(acquired).isTrue();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT lock_until <= now() FROM trading.scheduler_locks WHERE name = ?", Boolean.class, lock)).isTrue();
        assertThat(jdbcTemplate.queryForObject(
                "SELECT finished_at IS NULL FROM trading.scheduler_locks WHERE name = ?", Boolean.class, lock)).isTrue();
        AtomicBoolean retried = new AtomicBoolean();
        assertThat(lockService.tryRunJob(lock, Duration.ofMinutes(30), () -> { retried.set(true); return true; })).isTrue();
        assertThat(retried).isTrue();
    }

    @Test
    void tryRunJob_작업이_true면_완료를_기록하고_TTL까지_락을_유지한다() throws InterruptedException {
        String lock = "test-run-job-ok";

        assertThat(lockService.tryRunJob(lock, Duration.ofMinutes(30), () -> true)).isTrue();

        assertThat(jdbcTemplate.queryForObject(
                "SELECT finished_at IS NOT NULL AND lock_until > now() FROM trading.scheduler_locks WHERE name = ?",
                Boolean.class, lock)).isTrue();
        AtomicBoolean ranAgain = new AtomicBoolean();
        assertThat(lockService.tryRunJob(lock, Duration.ofMinutes(30), () -> { ranAgain.set(true); return true; })).isFalse();
        assertThat(ranAgain).isFalse();
    }

    @Test
    void takeOverJob_작업이_false면_인수한_락을_바로_푼다() throws InterruptedException {
        jdbcTemplate.update("""
                INSERT INTO trading.scheduler_locks (name, lock_until, locked_at, locked_by, finished_at)
                VALUES (?, now() + interval '2 hours', now(), 'dead-host-1@dead', NULL)
                """, LOCK);

        assertThat(lockService.takeOverJob(LOCK, Duration.ofHours(3), () -> false)).isTrue();

        assertThat(jdbcTemplate.queryForObject(
                "SELECT lock_until <= now() AND finished_at IS NULL FROM trading.scheduler_locks WHERE name = ?", Boolean.class, LOCK)).isTrue();
    }

    @Test
    void lastFinishedAt_returnsCompletionTimeOnlyAfterSuccess() throws InterruptedException {
        assertThat(lockService.lastFinishedAt(LOCK)).isEmpty(); // 실행한 적 없음

        lockService.tryRun(LOCK, Duration.ofHours(3), () -> assertThat(lockService.lastFinishedAt(LOCK)).isEmpty()); // 실행 중

        assertThat(lockService.lastFinishedAt(LOCK)).isPresent();
    }
}
