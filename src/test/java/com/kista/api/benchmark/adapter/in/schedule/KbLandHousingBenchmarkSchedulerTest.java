package com.kista.api.benchmark.adapter.in.schedule;

import com.kista.api.benchmark.application.service.HousingBenchmarkService;
import com.kista.shared.platform.scheduling.LockedJobRunner;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

// 락·실패 해제·건너뜀 알림은 LockedJobRunnerTest가 검증 — 여기선 락 이름·표시명·작업만 확인한다
class KbLandHousingBenchmarkSchedulerTest {

    private final HousingBenchmarkService housingBenchmarkService = mock(HousingBenchmarkService.class);
    private final LockedJobRunner lockedJobRunner = mock(LockedJobRunner.class);
    private final KbLandHousingBenchmarkScheduler scheduler = new KbLandHousingBenchmarkScheduler(housingBenchmarkService, lockedJobRunner);

    @Test
    void run_락_이름과_작업을_넘긴다() throws InterruptedException {
        scheduler.run();

        ArgumentCaptor<Runnable> job = ArgumentCaptor.forClass(Runnable.class);
        verify(lockedJobRunner).run(eq("kbland-housing-benchmark"), eq(Duration.ofMinutes(30)), eq("KB Land 주택 벤치마크 수집 스케쥴러"), job.capture());
        job.getValue().run();
        verify(housingBenchmarkService).fetchQuintilePrices();
    }

    @Test
    void runNow_크론과_같은_락_이름으로_같은_작업을_돌린다() throws InterruptedException {
        scheduler.runNow();

        ArgumentCaptor<Runnable> job = ArgumentCaptor.forClass(Runnable.class);
        verify(lockedJobRunner).runManually(eq("kbland-housing-benchmark"), eq(Duration.ofMinutes(30)), eq("KB Land 주택 벤치마크 수집 스케쥴러"), job.capture());
        job.getValue().run();
        verify(housingBenchmarkService).fetchQuintilePrices();
    }
}
