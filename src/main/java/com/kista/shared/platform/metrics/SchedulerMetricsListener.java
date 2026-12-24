package com.kista.shared.platform.metrics;

import com.kista.shared.platform.scheduling.SchedulerLifecycleEvent;
import com.kista.shared.platform.scheduling.SchedulerLifecycleEvent.Phase;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

// 스케쥴러 실행 결과 횟수와 마지막 성공 시각 지표 — SchedulerJobRunner를 거치는 작업만 센다.
// 동기 @EventListener인 이유: EPR 행을 남기지 않고, 지표는 재발행으로 다시 세면 안 된다.
@Component
@RequiredArgsConstructor
public class SchedulerMetricsListener {

    static final String RUNS = "kista.scheduler.runs";
    static final String LAST_SUCCESS = "kista.scheduler.last.success";
    // 태그 이름에 job을 쓰지 않는다 — OTLP를 Prometheus로 옮길 때 service.name이 job 라벨을 덮어쓴다
    static final String TAG = "scheduler";

    private final MeterRegistry registry;
    private final Map<String, AtomicLong> lastSuccess = new ConcurrentHashMap<>(); // 스케쥴러 표시명 → 마지막 성공 시각(epoch 초)

    @EventListener
    void on(SchedulerLifecycleEvent event) {
        String outcome = event.phase().name().toLowerCase(Locale.ROOT);
        if ("started".equals(outcome)) return; // 결과가 아니다. 상수 STARTED는 곧 없어져 이름으로 비교한다
        registry.counter(RUNS, TAG, event.jobName(), "outcome", outcome).increment();
        if (event.phase() == Phase.COMPLETED) {
            long now = TimeUnit.MILLISECONDS.toSeconds(registry.config().clock().wallTime());
            lastSuccess.computeIfAbsent(event.jobName(), name -> registerLastSuccess(name, now)).set(now);
        }
    }

    // 첫 성공 때 등록한다 — 재기동 직후 값 0이 1970년으로 보이지 않게
    private AtomicLong registerLastSuccess(String jobName, long now) {
        AtomicLong epochSeconds = new AtomicLong(now);
        Gauge.builder(LAST_SUCCESS, epochSeconds, AtomicLong::get)
                .tag(TAG, jobName)
                .baseUnit("seconds")
                .description("스케쥴러 마지막 성공 시각(epoch 초)")
                .register(registry);
        return epochSeconds;
    }
}
