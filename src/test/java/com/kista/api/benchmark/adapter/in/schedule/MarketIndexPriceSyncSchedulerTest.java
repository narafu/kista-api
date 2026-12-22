package com.kista.api.benchmark.adapter.in.schedule;

import com.kista.api.benchmark.application.service.MarketIndexPriceSyncService;
import com.kista.shared.platform.scheduling.LockedJobRunner;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

// 락·실패 해제·건너뜀 알림은 LockedJobRunnerTest가 검증 — 여기선 락 이름·표시명·작업만 확인한다
class MarketIndexPriceSyncSchedulerTest {

    private final MarketIndexPriceSyncService marketIndexPriceSyncService = mock(MarketIndexPriceSyncService.class);
    private final LockedJobRunner lockedJobRunner = mock(LockedJobRunner.class);
    private final MarketIndexPriceSyncScheduler scheduler = new MarketIndexPriceSyncScheduler(marketIndexPriceSyncService, lockedJobRunner);

    @Test
    void run_락_이름과_작업을_넘긴다() throws InterruptedException {
        scheduler.run();

        ArgumentCaptor<Runnable> job = ArgumentCaptor.forClass(Runnable.class);
        verify(lockedJobRunner).run(eq("market-index-price-sync"), eq(Duration.ofMinutes(30)), eq("벤치마크 ETF 지수 종가 동기화 스케쥴러"), job.capture());
        job.getValue().run();
        verify(marketIndexPriceSyncService).syncAndSave();
    }

    @Test
    void runNow_크론과_같은_락_이름으로_같은_작업을_돌린다() throws InterruptedException {
        scheduler.runNow();

        ArgumentCaptor<Runnable> job = ArgumentCaptor.forClass(Runnable.class);
        verify(lockedJobRunner).runManually(eq("market-index-price-sync"), eq(Duration.ofMinutes(30)), eq("벤치마크 ETF 지수 종가 동기화 스케쥴러"), job.capture());
        job.getValue().run();
        verify(marketIndexPriceSyncService).syncAndSave();
    }
}
