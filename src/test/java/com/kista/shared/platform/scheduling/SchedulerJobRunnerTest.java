package com.kista.shared.platform.scheduling;

import com.kista.shared.platform.scheduling.SchedulerLifecycleEvent.Phase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class SchedulerJobRunnerTest {

    @Mock ApplicationEventPublisher events;
    SchedulerJobRunner runner;

    @BeforeEach
    void setUp() {
        runner = new SchedulerJobRunner(events);
    }

    @Test
    void 정상_완료_시_COMPLETED_이벤트만_발행한다() throws InterruptedException {
        assertThat(runner.run("장 개시 스케쥴러", List::of, contexts -> {})).isTrue();

        ArgumentCaptor<SchedulerLifecycleEvent> captor = ArgumentCaptor.forClass(SchedulerLifecycleEvent.class);
        verify(events).publishEvent(captor.capture());
        assertThat(captor.getAllValues()).extracting(SchedulerLifecycleEvent::phase)
                .containsExactly(Phase.COMPLETED);
        assertThat(captor.getAllValues()).allSatisfy(e -> assertThat(e.jobName()).isEqualTo("장 개시 스케쥴러"));
    }

    @Test
    void 일반_예외_시_FAILED_이벤트만_발행하고_COMPLETED는_발행하지_않는다() throws InterruptedException {
        assertThat(runner.run("마감 매매 스케쥴러", List::of,
                contexts -> { throw new IllegalStateException("boom"); })).isFalse();

        ArgumentCaptor<SchedulerLifecycleEvent> captor = ArgumentCaptor.forClass(SchedulerLifecycleEvent.class);
        verify(events).publishEvent(captor.capture());
        assertThat(captor.getAllValues()).extracting(SchedulerLifecycleEvent::phase)
                .containsExactly(Phase.FAILED);
        assertThat(captor.getValue().errorMessage()).isEqualTo("boom");
    }

    @Test
    void 인터럽트_발생_시_FAILED_이벤트_발행_후_rethrow한다() {
        // 인터럽트를 삼키면 SchedulerLockService가 성공으로 간주해 락을 TTL까지 유지 → 수동 복구 불가
        assertThatThrownBy(() -> runner.run("마감 매매 스케쥴러", List::of,
                contexts -> { throw new InterruptedException("배포 재시작"); }))
                .isInstanceOf(InterruptedException.class);

        ArgumentCaptor<SchedulerLifecycleEvent> captor = ArgumentCaptor.forClass(SchedulerLifecycleEvent.class);
        verify(events).publishEvent(captor.capture());
        assertThat(captor.getValue().phase()).isEqualTo(Phase.FAILED);
    }

    @Test
    void Runnable_작업_예외_시_FAILED_이벤트만_발행하고_false를_돌려준다() {
        assertThat(runner.run("FearGreed 수집", () -> { throw new IllegalStateException("boom"); })).isFalse();

        ArgumentCaptor<SchedulerLifecycleEvent> captor = ArgumentCaptor.forClass(SchedulerLifecycleEvent.class);
        verify(events).publishEvent(captor.capture());
        assertThat(captor.getAllValues()).extracting(SchedulerLifecycleEvent::phase)
                .containsExactly(Phase.FAILED);
    }

    @Test
    void Runnable_작업_정상_완료_시_true를_돌려준다() {
        assertThat(runner.run("KB Land 수집", () -> { })).isTrue();
    }

    @Test
    void skipped는_SKIPPED_이벤트를_발행한다() {
        runner.skipped("KB Land 수집 수동");

        ArgumentCaptor<SchedulerLifecycleEvent> captor = ArgumentCaptor.forClass(SchedulerLifecycleEvent.class);
        verify(events).publishEvent(captor.capture());
        assertThat(captor.getValue().phase()).isEqualTo(Phase.SKIPPED);
        assertThat(captor.getValue().jobName()).isEqualTo("KB Land 수집 수동");
    }
}
