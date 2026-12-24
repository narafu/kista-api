package com.kista.api.finance.adapter.in.schedule;

import com.kista.api.finance.adapter.out.persistence.FinanceAccountStore;
import com.kista.shared.platform.scheduling.LockedJobRunner;
import com.kista.shared.support.FixedClockTestConfig;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.time.Instant;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class FinanceDeletedAccountCleanupSchedulerTest {

    @Test
    void 지운_지_30일_지난_계좌의_계좌번호를_비운다() throws InterruptedException {
        FinanceAccountStore port = mock(FinanceAccountStore.class);
        LockedJobRunner runner = mock(LockedJobRunner.class);

        new FinanceDeletedAccountCleanupScheduler(port, runner, FixedClockTestConfig.FIXED).cleanup();

        ArgumentCaptor<Runnable> job = ArgumentCaptor.forClass(Runnable.class);
        verify(runner).run(eq("finance-deleted-account-cleanup"), eq(Duration.ofMinutes(30)), eq("가계부 삭제 계좌 정리 스케쥴러"), job.capture());
        job.getValue().run();
        verify(port).blankAccountNoDeletedBefore(Instant.now(FixedClockTestConfig.FIXED).minus(Duration.ofDays(30)));
    }
}
