package com.kista.api.ops.adapter.in.schedule;

import com.kista.api.ops.adapter.out.persistence.audit.AppErrorLogStore;
import com.kista.shared.platform.role.ConditionalOnWorkerRole;
import com.kista.shared.platform.scheduling.LockedJobRunner;
import com.kista.shared.platform.time.TimeZones;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.stream.Collectors;

// 매일 04:10 KST — 보존 기한이 지난 오류 로그 삭제 (기한 근거: decisions.md "운영 데이터 보존 기간")
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnWorkerRole
class AppErrorLogCleanupScheduler {

    private static final Duration RESOLVED_RETENTION = Duration.ofDays(30); // 처리한 로그 — 처리 시각부터
    private static final Duration RETENTION = Duration.ofDays(90);          // 모든 로그 — 생긴 시각부터

    private final AppErrorLogStore appErrorLogStore;
    private final LockedJobRunner lockedJobRunner;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 고정 Clock 주입

    @Scheduled(cron = "0 10 4 * * *", zone = TimeZones.KST_ID)
    void cleanup() throws InterruptedException {
        lockedJobRunner.run("app-error-log-cleanup", Duration.ofMinutes(30), "오류 로그 정리 스케쥴러", () -> {
            Instant now = Instant.now(clock);
            Map<String, Long> deleted = appErrorLogStore.deleteExpired(now.minus(RESOLVED_RETENTION), now.minus(RETENTION));
            if (!deleted.isEmpty()) log.info("오류 로그 정리: {}", summarize(deleted));
            log.info("오류 로그 {}건 정리 완료", deleted.values().stream().mapToLong(Long::longValue).sum());
        });
    }

    // 많이 지운 유형 20개만 — error_type은 비로그인 리포트가 보낸 값일 수 있어 개수를 제한하고, 줄바꿈으로 로그를 위조하지 못하게 제어 문자를 지운다
    static String summarize(Map<String, Long> deleted) {
        return deleted.entrySet().stream()
                .sorted(Map.Entry.<String, Long>comparingByValue().reversed())
                .limit(20)
                .map(e -> e.getKey().replaceAll("\\p{Cntrl}", " ") + " " + e.getValue() + "건")
                .collect(Collectors.joining(", "));
    }
}
