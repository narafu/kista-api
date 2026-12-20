package com.kista.shared.platform.metrics;

import io.micrometer.registry.otlp.OtlpMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.micrometer.metrics.autoconfigure.MetricsAutoConfiguration;
import org.springframework.boot.micrometer.metrics.autoconfigure.export.otlp.OtlpMetricsExportAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

// 운영 Grafana Cloud 지표는 OtlpMeterRegistry의 OTLP push로만 간다(application-prod.yml management.otlp.metrics.export).
// Boot 4의 자동설정은 spring-boot-opentelemetry의 OpenTelemetryProperties를 @ConditionalOnClass로 요구해서,
// 그 모듈이 classpath에서 빠지면 오류 없이 레지스트리만 사라진다 — 의존성 회귀를 이 테스트로 잡는다.
class OtlpMetricsExportWiringTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(MetricsAutoConfiguration.class, OtlpMetricsExportAutoConfiguration.class));

    @Test
    void OTLP_push가_켜지면_OtlpMeterRegistry가_생성된다() {
        runner.withPropertyValues(
                        "management.otlp.metrics.export.enabled=true",
                        "management.otlp.metrics.export.url=http://127.0.0.1:1/v1/metrics",
                        "management.otlp.metrics.export.step=1h")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context).hasSingleBean(OtlpMeterRegistry.class);
                });
    }
}
