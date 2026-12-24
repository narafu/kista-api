package com.kista.tradingcore.trading.adapter.in.schedule;

import com.kista.shared.platform.role.ConditionalOnWorkerRole;
import com.kista.shared.platform.scheduling.SchedulerJobRunner;
import com.kista.shared.platform.scheduling.SchedulerLockService;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.trading.adapter.out.persistence.TradingBatchRunStore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;

// 매일 04:10 KST — 보존 기한이 지난 매매 배치 단계 기록·리포트 마커 삭제 (기한 근거: decisions.md "운영 데이터 보존 기간")
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnWorkerRole
class TradingBatchRunCleanupScheduler {

    private static final int RETENTION_DAYS = 180; // 거래일(KST) 기준

    private final TradingBatchRunStore tradingBatchRunStore;
    private final SchedulerJobRunner jobRunner;
    private final SchedulerLockService schedulerLockService;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 고정 Clock 주입

    @Scheduled(cron = "0 10 4 * * *", zone = TimeZones.KST_ID)
    void cleanup() throws InterruptedException {
        schedulerLockService.tryRunJob("trading-batch-run-cleanup", Duration.ofMinutes(30), () -> jobRunner.run("매매 배치 기록 정리 스케쥴러", () -> {
            int deleted = tradingBatchRunStore.deleteBefore(LocalDate.now(clock).minusDays(RETENTION_DAYS));
            log.info("매매 배치 기록 {}건 정리 완료", deleted);
        }));
    }
}
