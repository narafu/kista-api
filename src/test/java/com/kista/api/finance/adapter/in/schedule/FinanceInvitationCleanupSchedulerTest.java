package com.kista.api.finance.adapter.in.schedule;

import com.kista.api.finance.adapter.out.persistence.FinanceGroupStore;
import com.kista.shared.platform.scheduling.LockedJobRunner;
import com.kista.shared.support.FixedClockTestConfig;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.time.Instant;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class FinanceInvitationCleanupSchedulerTest {

    @Test
    void 끝난_지_30일_지난_초대를_지운다() throws InterruptedException {
        FinanceGroupStore port = mock(FinanceGroupStore.class);
        LockedJobRunner runner = mock(LockedJobRunner.class);

        new FinanceInvitationCleanupScheduler(port, runner, FixedClockTestConfig.FIXED).cleanup();

        ArgumentCaptor<Runnable> job = ArgumentCaptor.forClass(Runnable.class);
        verify(runner).run(eq("finance-invitation-cleanup"), eq(Duration.ofMinutes(30)), eq("가계부 초대 정리 스케쥴러"), job.capture());
        job.getValue().run();
        verify(port).deleteFinishedInvitations(Instant.now(FixedClockTestConfig.FIXED).minus(Duration.ofDays(30)));
    }
}
