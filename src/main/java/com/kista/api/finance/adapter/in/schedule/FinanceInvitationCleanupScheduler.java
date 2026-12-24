package com.kista.api.finance.adapter.in.schedule;

import com.kista.api.finance.adapter.out.persistence.FinanceGroupStore;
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

// 매일 04:10 KST — 끝난 지 오래된 가계부 초대 삭제 (기한 근거: decisions.md "운영 데이터 보존 기간")
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnWorkerRole
class FinanceInvitationCleanupScheduler {

    private static final Duration RETENTION = Duration.ofDays(30); // 만료 시각 또는 수락·거절 시각부터

    private final FinanceGroupStore financeGroupStore;
    private final LockedJobRunner lockedJobRunner;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 고정 Clock 주입

    @Scheduled(cron = "0 10 4 * * *", zone = TimeZones.KST_ID)
    void cleanup() throws InterruptedException {
        lockedJobRunner.run("finance-invitation-cleanup", Duration.ofMinutes(30), "가계부 초대 정리 스케쥴러", () -> {
            int deleted = financeGroupStore.deleteFinishedInvitations(Instant.now(clock).minus(RETENTION));
            log.info("끝난 가계부 초대 {}건 정리 완료", deleted);
        });
    }
}
