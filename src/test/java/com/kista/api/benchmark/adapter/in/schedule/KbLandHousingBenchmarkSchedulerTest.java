package com.kista.api.benchmark.adapter.in.schedule;

import com.kista.shared.platform.scheduling.SchedulerJobRunner;
import com.kista.shared.platform.scheduling.SchedulerLockService;
import com.kista.api.benchmark.application.service.HousingBenchmarkService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class KbLandHousingBenchmarkSchedulerTest {

    @Test
    void run_acquiresLockAndRunsHousingBenchmarkFetchJob() throws Exception {
        HousingBenchmarkService housingBenchmarkService = mock(HousingBenchmarkService.class);
        SchedulerJobRunner jobRunner = mock(SchedulerJobRunner.class);
        SchedulerLockService lockService = mock(SchedulerLockService.class);
        KbLandHousingBenchmarkScheduler scheduler = new KbLandHousingBenchmarkScheduler(housingBenchmarkService, jobRunner, lockService);

        scheduler.run();

        ArgumentCaptor<SchedulerLockService.LockedJob> taskCaptor = ArgumentCaptor.forClass(SchedulerLockService.LockedJob.class);
        verify(lockService).tryRunJob(eq("kbland-housing-benchmark"), eq(Duration.ofMinutes(30)), taskCaptor.capture());

        taskCaptor.getValue().run();

        ArgumentCaptor<Runnable> runnableCaptor = ArgumentCaptor.forClass(Runnable.class);
        verify(jobRunner).run(eq("KB Land 주택 벤치마크 수집 스케쥴러"), runnableCaptor.capture());
        runnableCaptor.getValue().run();

        verify(housingBenchmarkService).fetchQuintilePrices();
        assertThat(taskCaptor.getValue()).isNotNull();
    }

    @Test
    void runNow_락에_막히면_건너뜀을_알린다() throws Exception {
        SchedulerJobRunner jobRunner = mock(SchedulerJobRunner.class);
        SchedulerLockService lockService = mock(SchedulerLockService.class);
        org.mockito.Mockito.when(lockService.tryRunJob(eq("kbland-housing-benchmark"), eq(Duration.ofMinutes(30)), org.mockito.ArgumentMatchers.any()))
                .thenReturn(false);
        KbLandHousingBenchmarkScheduler scheduler = new KbLandHousingBenchmarkScheduler(mock(HousingBenchmarkService.class), jobRunner, lockService);

        scheduler.runNow();

        verify(jobRunner).skipped("KB Land 주택 벤치마크 수집 스케쥴러 수동");
    }
}
