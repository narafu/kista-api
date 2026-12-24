package com.kista.tradingcore.trading.adapter.in.schedule;

import com.kista.shared.platform.scheduling.SchedulerJobRunner;
import com.kista.shared.platform.scheduling.SchedulerLockService;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.trading.application.port.output.TradingBatchRunPort;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TradingBatchRunCleanupSchedulerTest {

    // 2026-12-24 04:10 KST = 2026-12-23 19:10 UTC — 거래일은 KST 날짜로 센다
    private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-23T19:10:00Z"), TimeZones.KST);

    @Test
    void 거래일이_KST로_180일_지난_기록을_지운다() throws InterruptedException {
        TradingBatchRunPort port = mock(TradingBatchRunPort.class);
        SchedulerJobRunner jobRunner = mock(SchedulerJobRunner.class);
        SchedulerLockService lockService = mock(SchedulerLockService.class);
        ArgumentCaptor<SchedulerLockService.LockedJob> locked = ArgumentCaptor.forClass(SchedulerLockService.LockedJob.class);
        when(lockService.tryRunJob(eq("trading-batch-run-cleanup"), eq(Duration.ofMinutes(30)), locked.capture())).thenReturn(true);

        new TradingBatchRunCleanupScheduler(port, jobRunner, lockService, CLOCK).cleanup();
        locked.getValue().run();

        ArgumentCaptor<Runnable> job = ArgumentCaptor.forClass(Runnable.class);
        verify(jobRunner).run(eq("매매 배치 기록 정리 스케쥴러"), job.capture());
        job.getValue().run();
        verify(port).deleteBefore(LocalDate.of(2026, 6, 27));
    }
}
