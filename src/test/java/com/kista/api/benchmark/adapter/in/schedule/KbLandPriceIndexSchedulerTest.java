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

class KbLandPriceIndexSchedulerTest {

    @Test
    void run_acquiresLockAndRunsTwentyYearFetchJob() throws Exception {
        HousingBenchmarkService housingBenchmarkService = mock(HousingBenchmarkService.class);
        SchedulerJobRunner jobRunner = mock(SchedulerJobRunner.class);
        SchedulerLockService lockService = mock(SchedulerLockService.class);
        KbLandPriceIndexScheduler scheduler = new KbLandPriceIndexScheduler(housingBenchmarkService, jobRunner, lockService);

        scheduler.run();

        // 5분위 배치와 별도 락 이름 사용 — 대용량 주간 지수 배치가 소용량 배치에 무음 차단되지 않도록 함
        ArgumentCaptor<SchedulerLockService.LockedJob> taskCaptor = ArgumentCaptor.forClass(SchedulerLockService.LockedJob.class);
        verify(lockService).tryRunJob(eq("kbland-price-index"), eq(Duration.ofMinutes(30)), taskCaptor.capture());

        taskCaptor.getValue().run();

        ArgumentCaptor<Runnable> runnableCaptor = ArgumentCaptor.forClass(Runnable.class);
        verify(jobRunner).run(eq("KB Land 주간 아파트 매매가격지수 수집 스케쥴러"), runnableCaptor.capture());
        runnableCaptor.getValue().run();

        // 매주 20년 전체를 다시 받아 과거 구간의 KB Land 보정까지 반영한다.
        verify(housingBenchmarkService).fetchWeeklyIndex(20);
        assertThat(taskCaptor.getValue()).isNotNull();
    }

    @Test
    void runNow_sharesCronLockAndLabelsManualRun() throws Exception {
        HousingBenchmarkService housingBenchmarkService = mock(HousingBenchmarkService.class);
        SchedulerJobRunner jobRunner = mock(SchedulerJobRunner.class);
        SchedulerLockService lockService = mock(SchedulerLockService.class);
        KbLandPriceIndexScheduler scheduler = new KbLandPriceIndexScheduler(housingBenchmarkService, jobRunner, lockService);

        scheduler.runNow();

        ArgumentCaptor<SchedulerLockService.LockedJob> taskCaptor = ArgumentCaptor.forClass(SchedulerLockService.LockedJob.class);
        verify(lockService).tryRunJob(eq("kbland-price-index"), eq(Duration.ofMinutes(30)), taskCaptor.capture());
        taskCaptor.getValue().run();

        ArgumentCaptor<Runnable> runnableCaptor = ArgumentCaptor.forClass(Runnable.class);
        verify(jobRunner).run(eq("KB Land 주간 아파트 매매가격지수 수집 스케쥴러 수동"), runnableCaptor.capture());
        runnableCaptor.getValue().run();
        verify(housingBenchmarkService).fetchWeeklyIndex(20);
    }

    @Test
    void runNow_락에_막히면_건너뜀을_알린다() throws Exception {
        SchedulerJobRunner jobRunner = mock(SchedulerJobRunner.class);
        SchedulerLockService lockService = mock(SchedulerLockService.class);
        org.mockito.Mockito.when(lockService.tryRunJob(eq("kbland-price-index"), eq(Duration.ofMinutes(30)), org.mockito.ArgumentMatchers.any()))
                .thenReturn(false);
        KbLandPriceIndexScheduler scheduler = new KbLandPriceIndexScheduler(mock(HousingBenchmarkService.class), jobRunner, lockService);

        scheduler.runNow();

        verify(jobRunner).skipped("KB Land 주간 아파트 매매가격지수 수집 스케쥴러 수동");
    }
}
