package com.kista.api.user.adapter.in.schedule;

import com.kista.api.user.application.service.SignupCanceller;
import com.kista.api.user.domain.model.SignupNotCancellableException;
import com.kista.shared.platform.scheduling.LockedJobRunner;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

class SignupCleanupSchedulerTest {

    private final SignupCanceller canceller = mock(SignupCanceller.class);
    private final UUID first = UUID.randomUUID(), next = UUID.randomUUID();

    @Test
    void 한_건이_실패해도_나머지를_지우고_끝에서_실패로_알린다() throws InterruptedException {
        doThrow(new IllegalArgumentException("주입된 실패")).when(canceller).cancel(first);

        assertThatThrownBy(() -> job().run()).isInstanceOf(IllegalStateException.class).hasMessageContaining("1건");
        verify(canceller).cancel(next);
    }

    // 정리 직전에 동의한 사용자 — 장애가 아니다
    @Test
    void 지울_수_없는_가입은_건너뛰고_실패로_세지_않는다() throws InterruptedException {
        doThrow(new SignupNotCancellableException()).when(canceller).cancel(first);

        assertThatCode(() -> job().run()).doesNotThrowAnyException();
        verify(canceller).cancel(next);
    }

    private Runnable job() throws InterruptedException {
        LockedJobRunner runner = mock(LockedJobRunner.class);
        when(canceller.findExpired()).thenReturn(List.of(first, next));
        new SignupCleanupScheduler(canceller, runner).cleanup();
        ArgumentCaptor<Runnable> job = ArgumentCaptor.forClass(Runnable.class);
        verify(runner).run(eq("signup-cleanup"), eq(Duration.ofMinutes(30)), eq("동의 전 가입 정리 스케쥴러"), job.capture());
        return job.getValue();
    }
}
