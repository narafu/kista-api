package com.kista.tradingcore.trading.adapter.in.schedule;

import com.kista.shared.platform.scheduling.SchedulerLockService;
import com.kista.shared.support.FixedClockTestConfig;
import com.kista.tradingcore.trading.application.port.output.OrderPort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.time.LocalDate;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class UnsubmittedOrderCleanupSchedulerTest {

    @Mock OrderPort orderPort;
    @Mock SchedulerLockService schedulerLockService;

    @Test
    void 오늘_이전_거래일만_정리한다() throws InterruptedException {
        // 2026-01-06 12:00 KST
        new UnsubmittedOrderCleanupScheduler(orderPort, schedulerLockService, FixedClockTestConfig.FIXED).run();

        ArgumentCaptor<SchedulerLockService.LockedTask> job = ArgumentCaptor.forClass(SchedulerLockService.LockedTask.class);
        verify(schedulerLockService).tryRun(eq("unsubmitted-order-cleanup"), eq(Duration.ofMinutes(30)), job.capture());
        job.getValue().run();
        verify(orderPort).failUnsubmittedBefore(LocalDate.of(2026, 1, 6));
    }
}
