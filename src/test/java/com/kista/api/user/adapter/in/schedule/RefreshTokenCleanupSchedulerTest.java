package com.kista.api.user.adapter.in.schedule;

import com.kista.api.user.application.service.TokenService;
import com.kista.shared.platform.scheduling.LockedJobRunner;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RefreshTokenCleanupSchedulerTest {

    @Mock TokenService tokenService;
    @Mock LockedJobRunner lockedJobRunner;
    @InjectMocks RefreshTokenCleanupScheduler scheduler;

    @Test
    void cleanupExpiredTokens_락_이름과_작업을_넘긴다() throws InterruptedException {
        when(tokenService.cleanupExpiredTokens()).thenReturn(3);

        scheduler.cleanupExpiredTokens();

        ArgumentCaptor<Runnable> jobCaptor = ArgumentCaptor.forClass(Runnable.class);
        verify(lockedJobRunner).run(eq("refresh-token-expired-cleanup"), eq(Duration.ofMinutes(30)), eq("만료 RT 정리 스케쥴러"), jobCaptor.capture());
        jobCaptor.getValue().run();
        verify(tokenService).cleanupExpiredTokens();
    }
}
