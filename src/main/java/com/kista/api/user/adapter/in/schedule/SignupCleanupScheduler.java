package com.kista.api.user.adapter.in.schedule;

import com.kista.api.user.application.service.SignupCanceller;
import com.kista.api.user.domain.model.SignupNotCancellableException;
import com.kista.shared.platform.role.ConditionalOnWorkerRole;
import com.kista.shared.platform.scheduling.LockedJobRunner;
import com.kista.shared.platform.time.TimeZones;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

// 매시 40분 — 약관에 동의하지 않고 하루가 지난 신규 가입 정보 삭제
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnWorkerRole
class SignupCleanupScheduler {

    private final SignupCanceller canceller;
    private final LockedJobRunner lockedJobRunner;

    // 작업 이름은 SchedulerNotifier가 완료 알림을 거르는 데 쓴다 — 바꾸면 함께 고친다
    @Scheduled(cron = "0 40 * * * *", zone = TimeZones.KST_ID)
    void cleanup() throws InterruptedException {
        lockedJobRunner.run("signup-cleanup", Duration.ofMinutes(30), "동의 전 가입 정리 스케쥴러", () -> {
            List<UUID> targets = canceller.findExpired();
            int deleted = 0;
            int failed = 0;
            for (UUID userId : targets) {
                // 한 사용자의 실패가 나머지를 막지 않게 하고, 실패가 있었으면 끝에서 던져 관리자에게 알린다
                try {
                    canceller.cancel(userId);
                    deleted++;
                } catch (SignupNotCancellableException _) {
                    log.warn("[userId={}] 동의 전 가입 정리 건너뜀 — 방금 동의했거나 남겨야 할 데이터가 있다", userId);
                } catch (RuntimeException e) {
                    log.error("[userId={}] 동의 전 가입 정리 실패", userId, e);
                    failed++;
                }
            }
            if (!targets.isEmpty()) log.info("동의 전 가입 {}건 중 {}건 삭제", targets.size(), deleted);
            if (failed > 0) throw new IllegalStateException("동의 전 가입 " + failed + "건을 지우지 못했습니다.");
        });
    }
}
