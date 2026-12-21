package com.kista.api.benchmark.adapter.in.schedule;

import com.kista.shared.platform.scheduling.SchedulerJobRunner;
import com.kista.shared.platform.scheduling.SchedulerLockService;
import com.kista.api.benchmark.application.service.MarketIndexPriceSyncService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class MarketIndexPriceSyncSchedulerTest {

    @Test
    void run_acquiresLockAndRunsMarketIndexPriceSyncJob() throws Exception {
        MarketIndexPriceSyncService marketIndexPriceSyncService = mock(MarketIndexPriceSyncService.class);
        SchedulerJobRunner jobRunner = mock(SchedulerJobRunner.class);
        SchedulerLockService lockService = mock(SchedulerLockService.class);
        MarketIndexPriceSyncScheduler scheduler = new MarketIndexPriceSyncScheduler(marketIndexPriceSyncService, jobRunner, lockService);

        scheduler.run();

        ArgumentCaptor<SchedulerLockService.LockedJob> taskCaptor = ArgumentCaptor.forClass(SchedulerLockService.LockedJob.class);
        verify(lockService).tryRunJob(eq("market-index-price-sync"), eq(Duration.ofMinutes(30)), taskCaptor.capture());

        taskCaptor.getValue().run();

        ArgumentCaptor<Runnable> runnableCaptor = ArgumentCaptor.forClass(Runnable.class);
        verify(jobRunner).run(eq("벤치마크 ETF 지수 종가 동기화 스케쥴러"), runnableCaptor.capture());
        runnableCaptor.getValue().run();

        verify(marketIndexPriceSyncService).syncAndSave();
        assertThat(taskCaptor.getValue()).isNotNull();
    }

    @Test
    void runNow_sharesCronLockAndRunsManualJob() throws Exception {
        MarketIndexPriceSyncService marketIndexPriceSyncService = mock(MarketIndexPriceSyncService.class);
        SchedulerJobRunner jobRunner = mock(SchedulerJobRunner.class);
        SchedulerLockService lockService = mock(SchedulerLockService.class);
        MarketIndexPriceSyncScheduler scheduler = new MarketIndexPriceSyncScheduler(marketIndexPriceSyncService, jobRunner, lockService);

        scheduler.runNow();

        // 크론과 같은 락 이름 — 수동 실행과 09:00 크론이 겹치지 않음
        ArgumentCaptor<SchedulerLockService.LockedJob> taskCaptor = ArgumentCaptor.forClass(SchedulerLockService.LockedJob.class);
        verify(lockService).tryRunJob(eq("market-index-price-sync"), eq(Duration.ofMinutes(30)), taskCaptor.capture());
        taskCaptor.getValue().run();

        ArgumentCaptor<Runnable> runnableCaptor = ArgumentCaptor.forClass(Runnable.class);
        verify(jobRunner).run(eq("벤치마크 ETF 지수 종가 동기화 스케쥴러 수동"), runnableCaptor.capture());
        runnableCaptor.getValue().run();

        verify(marketIndexPriceSyncService).syncAndSave();
    }

    @Test
    void runNow_락에_막히면_건너뜀을_알린다() throws Exception {
        SchedulerJobRunner jobRunner = mock(SchedulerJobRunner.class);
        SchedulerLockService lockService = mock(SchedulerLockService.class);
        org.mockito.Mockito.when(lockService.tryRunJob(eq("market-index-price-sync"), eq(Duration.ofMinutes(30)), org.mockito.ArgumentMatchers.any()))
                .thenReturn(false);
        MarketIndexPriceSyncScheduler scheduler = new MarketIndexPriceSyncScheduler(mock(MarketIndexPriceSyncService.class), jobRunner, lockService);

        scheduler.runNow();

        verify(jobRunner).skipped("벤치마크 ETF 지수 종가 동기화 스케쥴러 수동");
    }
}
