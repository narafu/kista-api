package com.kista.shared.platform.metrics;

import com.kista.shared.platform.scheduling.SchedulerJobRunner;
import com.kista.shared.platform.scheduling.SchedulerLifecycleEvent;
import io.micrometer.core.instrument.MockClock;
import io.micrometer.core.instrument.simple.SimpleConfig;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class SchedulerMetricsListenerTest {

    private static final String JOB = "공포탐욕지수 수집 스케쥴러";

    private final MockClock clock = new MockClock();
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry(SimpleConfig.DEFAULT, clock);
    private final SchedulerMetricsListener listener = new SchedulerMetricsListener(registry);

    @Test
    void 완료와_실패를_결과별로_센다() {
        listener.on(SchedulerLifecycleEvent.completed(JOB));
        listener.on(SchedulerLifecycleEvent.failed(JOB, new IllegalStateException("x")));
        listener.on(SchedulerLifecycleEvent.failed(JOB, new IllegalStateException("x")));

        assertThat(runs("completed")).isEqualTo(1);
        assertThat(runs("failed")).isEqualTo(2);
    }

    @Test
    void 성공할_때만_마지막_성공_시각을_갱신한다() {
        listener.on(SchedulerLifecycleEvent.failed(JOB, new IllegalStateException("x")));
        assertThat(registry.find(SchedulerMetricsListener.LAST_SUCCESS).gauge()).isNull(); // 성공 전엔 0(1970년)을 내보내지 않는다

        listener.on(SchedulerLifecycleEvent.completed(JOB));
        long first = clock.wallTime() / 1000;
        assertThat(lastSuccess()).isEqualTo(first);

        clock.add(Duration.ofHours(5));
        listener.on(SchedulerLifecycleEvent.failed(JOB, new IllegalStateException("x")));
        assertThat(lastSuccess()).isEqualTo(first);

        listener.on(SchedulerLifecycleEvent.completed(JOB));
        assertThat(lastSuccess()).isEqualTo(first + Duration.ofHours(5).toSeconds());
    }

    // package-private @EventListener가 실제 컨텍스트에서 SchedulerJobRunner 이벤트를 받고, 시작은 결과로 세지 않는다
    @Test
    void 작업_실행_한_번은_완료_한_번으로만_센다() {
        try (var context = new AnnotationConfigApplicationContext()) {
            context.registerBean(SimpleMeterRegistry.class, () -> registry);
            context.register(SchedulerMetricsListener.class, SchedulerJobRunner.class);
            context.refresh();

            context.getBean(SchedulerJobRunner.class).run(JOB, () -> { });

            assertThat(registry.get(SchedulerMetricsListener.RUNS).counters()).hasSize(1);
            assertThat(runs("completed")).isEqualTo(1);
        }
    }

    private double runs(String outcome) {
        return registry.get(SchedulerMetricsListener.RUNS).tags("scheduler", JOB, "outcome", outcome).counter().count();
    }

    private double lastSuccess() {
        return registry.get(SchedulerMetricsListener.LAST_SUCCESS).tag("scheduler", JOB).gauge().value();
    }
}
