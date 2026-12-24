package com.kista.api.user.adapter.in.schedule;

import com.kista.api.user.application.service.WithdrawnUserPurger;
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

// 매일 04:20 KST — 탈퇴 30일이 지난 사용자의 개인정보 정리
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnWorkerRole
class WithdrawnUserPurgeScheduler {

    private final WithdrawnUserPurger purger;
    private final LockedJobRunner lockedJobRunner;

    @Scheduled(cron = "0 20 4 * * *", zone = TimeZones.KST_ID)
    void purge() throws InterruptedException {
        lockedJobRunner.run("withdrawn-user-purge", Duration.ofMinutes(30), "탈퇴 사용자 개인정보 정리 스케쥴러", () -> {
            List<UUID> targets = purger.findTargets();
            int failed = 0;
            for (UUID userId : targets) {
                // 한 사용자의 실패가 나머지를 막지 않게 하고, 실패가 있었으면 끝에서 던져 관리자에게 알린다
                try {
                    purger.purge(userId);
                } catch (RuntimeException e) {
                    log.error("[userId={}] 탈퇴 사용자 개인정보 정리 실패", userId, e);
                    failed++;
                }
            }
            log.info("탈퇴 사용자 {}명 중 {}명 개인정보 정리 완료", targets.size(), targets.size() - failed);
            if (failed > 0) throw new IllegalStateException("탈퇴 사용자 " + failed + "명의 개인정보를 정리하지 못했습니다.");
        });
    }
}
