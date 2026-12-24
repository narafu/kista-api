package com.kista.api.user.adapter.in.schedule;

import com.kista.api.user.application.service.WithdrawnUserPurger;
import com.kista.shared.platform.scheduling.LockedJobRunner;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WithdrawnUserPurgeSchedulerTest {

    @Test
    void 한_사용자가_실패해도_나머지를_정리하고_끝에서_실패로_알린다() throws InterruptedException {
        WithdrawnUserPurger purger = mock(WithdrawnUserPurger.class);
        LockedJobRunner runner = mock(LockedJobRunner.class);
        UUID broken = UUID.randomUUID(), next = UUID.randomUUID();
        when(purger.findTargets()).thenReturn(List.of(broken, next));
        doThrow(new IllegalStateException("주입된 실패")).when(purger).purge(broken);

        new WithdrawnUserPurgeScheduler(purger, runner).purge();

        ArgumentCaptor<Runnable> job = ArgumentCaptor.forClass(Runnable.class);
        verify(runner).run(eq("withdrawn-user-purge"), eq(Duration.ofMinutes(30)), eq("탈퇴 사용자 개인정보 정리 스케쥴러"), job.capture());
        assertThatThrownBy(() -> job.getValue().run()).isInstanceOf(IllegalStateException.class).hasMessageContaining("1명");
        verify(purger).purge(next);
    }
}
