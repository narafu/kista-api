package com.kista.api.finance.adapter.in.schedule;

import com.kista.api.finance.adapter.out.persistence.FinanceAccountStore;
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

// 매일 04:10 KST — 지운 지 오래된 가계부 계좌의 계좌번호 비우기 (기한 근거: decisions.md "운영 데이터 보존 기간")
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnWorkerRole
class FinanceDeletedAccountCleanupScheduler {

    private static final Duration RETENTION = Duration.ofDays(30); // 삭제 시각부터 — 그 안에 복구하면 계좌번호도 돌아온다

    private final FinanceAccountStore financeAccountStore;
    private final LockedJobRunner lockedJobRunner;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 고정 Clock 주입

    @Scheduled(cron = "0 10 4 * * *", zone = TimeZones.KST_ID)
    void cleanup() throws InterruptedException {
        lockedJobRunner.run("finance-deleted-account-cleanup", Duration.ofMinutes(30), "가계부 삭제 계좌 정리 스케쥴러", () -> {
            int blanked = financeAccountStore.blankAccountNoDeletedBefore(Instant.now(clock).minus(RETENTION));
            log.info("지운 가계부 계좌 {}건의 계좌번호 정리 완료", blanked);
        });
    }
}
