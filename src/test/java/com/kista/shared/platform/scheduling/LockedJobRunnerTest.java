package com.kista.shared.platform.scheduling;

import com.kista.shared.platform.scheduling.SchedulerLifecycleEvent.Phase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class LockedJobRunnerTest {

    private static final String LOCK = "test-lock";
    private static final Duration TTL = Duration.ofMinutes(30);

    @Mock ApplicationEventPublisher events;
    @Mock SchedulerLockService lockService;

    LockedJobRunner runner;

    @BeforeEach
    void setUp() {
        runner = new LockedJobRunner(new SchedulerJobRunner(events), lockService);
    }

    @Test
    void run_락을_얻으면_작업을_돌리고_성패를_락에_전달한다() throws InterruptedException {
        when(lockService.tryRunJob(eq(LOCK), eq(TTL), any())).thenReturn(true);
        AtomicBoolean ran = new AtomicBoolean();

        assertThat(runner.run(LOCK, TTL, "수집", () -> ran.set(true))).isTrue();
        assertThat(lockedJob().run()).isTrue();
        assertThat(ran).isTrue();
        assertThat(publishedEvent()).isEqualTo(SchedulerLifecycleEvent.completed("수집"));
    }

    @Test
    void run_작업이_실패하면_락에_false를_돌려줘_바로_풀리게_한다() throws InterruptedException {
        runner.run(LOCK, TTL, "수집", () -> { throw new IllegalStateException("boom"); });

        assertThat(lockedJob().run()).isFalse();
        assertThat(publishedEvent().phase()).isEqualTo(Phase.FAILED);
    }

    @Test
    void run_락에_막히면_알리지_않는다() throws InterruptedException {
        assertThat(runner.run(LOCK, TTL, "수집", () -> { })).isFalse();

        verifyNoInteractions(events);
    }

    @Test
    void runManually_이름에_수동을_붙여_실행한다() throws InterruptedException {
        when(lockService.tryRunJob(eq(LOCK), eq(TTL), any())).thenReturn(true);

        runner.runManually(LOCK, TTL, "수집", () -> { });
        verifyNoInteractions(events); // 락을 얻었으면 건너뜀 알림 없음

        lockedJob().run();
        assertThat(publishedEvent()).isEqualTo(SchedulerLifecycleEvent.completed("수집 수동"));
    }

    @Test
    void runManually_락에_막히면_건너뜀을_알린다() throws InterruptedException {
        runner.runManually(LOCK, TTL, "수집", () -> { });

        assertThat(publishedEvent()).isEqualTo(SchedulerLifecycleEvent.skipped("수집 수동"));
    }

    // 락 서비스에 넘긴 작업 — mock이라 실행되지 않으므로 직접 꺼내 돌린다
    private SchedulerLockService.LockedJob lockedJob() throws InterruptedException {
        ArgumentCaptor<SchedulerLockService.LockedJob> captor = ArgumentCaptor.forClass(SchedulerLockService.LockedJob.class);
        verify(lockService).tryRunJob(eq(LOCK), eq(TTL), captor.capture());
        return captor.getValue();
    }

    private SchedulerLifecycleEvent publishedEvent() {
        ArgumentCaptor<SchedulerLifecycleEvent> captor = ArgumentCaptor.forClass(SchedulerLifecycleEvent.class);
        verify(events).publishEvent(captor.capture());
        return captor.getValue();
    }
}
