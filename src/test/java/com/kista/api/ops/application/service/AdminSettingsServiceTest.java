package com.kista.api.ops.application.service;

import com.kista.api.benchmark.domain.model.EtfBenchmarkSymbol;
import java.util.List;
import com.kista.tradingcore.trading.domain.model.StrategyFieldSettings;
import com.kista.tradingcore.trading.domain.model.StrategyCreationSettings;
import com.kista.shared.kernel.StrategyType;
import com.kista.api.ops.domain.model.BenchmarkFieldSettings;
import com.kista.api.ops.domain.model.BenchmarkSettings;
import com.kista.api.ops.adapter.out.persistence.audit.AuditLogStore;
import com.kista.api.ops.domain.model.AuditAction;
import com.kista.api.ops.domain.model.RuntimeSettings;
import com.kista.shared.kernel.Broker;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import static com.kista.api.ops.domain.model.RuntimeSettingsFixtures.withApproval;
import static com.kista.api.ops.domain.model.RuntimeSettingsFixtures.withBroker;

class AdminSettingsServiceTest {

    private final AuditLogStore auditLogStore = mock(AuditLogStore.class); // 감사 로그 대역
    private final RuntimeSettingsService runtimeSettingsService = mock(RuntimeSettingsService.class); // 설정 트랜잭션 경계 대역
    private final AdminSettingsService service = new AdminSettingsService(runtimeSettingsService, auditLogStore);

    @Test
    void updateSettings_logsOnlyChangedFlags() {
        UUID adminId = UUID.randomUUID();
        RuntimeSettings previous = RuntimeSettings.defaults();
        RuntimeSettings requested = withApproval(withBroker(previous, Broker.TOSS, false), false);
        when(runtimeSettingsService.update(requested, true))
                .thenReturn(new RuntimeSettingsService.Updated(previous, requested));

        assertThat(service.updateSettings(adminId, requested, true)).isEqualTo(requested);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
        verify(auditLogStore).log(eq(adminId), eq(AuditAction.RUNTIME_SETTINGS_UPDATE), isNull(), payload.capture());
        assertThat(payload.getValue()).containsOnly(
                Map.entry("approvalRequired", false), Map.entry("brokers", Map.of("TOSS", false)));
    }

    @Test
    void updateSettings_logsBeforeAndAfterOfStrategyOptionsAndBenchmarks() {
        RuntimeSettings previous = RuntimeSettings.defaults();
        BenchmarkSettings qqqOnly = new BenchmarkSettings(new BenchmarkFieldSettings<>(
                List.of(EtfBenchmarkSymbol.QQQ), EtfBenchmarkSymbol.QQQ));
        StrategyCreationSettings before = previous.strategy(StrategyType.INFINITE);
        StrategyCreationSettings after = new StrategyCreationSettings(before.enabled(), before.ticker(),
                new StrategyFieldSettings<>(false, List.of(40), 40), null, null, null);
        Map<StrategyType, StrategyCreationSettings> strategies = new EnumMap<>(previous.strategies());
        strategies.put(StrategyType.INFINITE, after);
        RuntimeSettings requested = new RuntimeSettings(previous.auth(), previous.brokers(), strategies, qqqOnly);
        when(runtimeSettingsService.update(requested, true))
                .thenReturn(new RuntimeSettingsService.Updated(previous, requested));

        service.updateSettings(UUID.randomUUID(), requested, true);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
        verify(auditLogStore).log(any(), eq(AuditAction.RUNTIME_SETTINGS_UPDATE), isNull(), payload.capture());
        assertThat(payload.getValue())
                .containsEntry("strategySettings", Map.of("INFINITE", Map.of("before", before, "after", after)))
                .containsEntry("benchmarks", Map.of("before", previous.benchmarks(), "after", qqqOnly))
                .doesNotContainKeys("strategies", "brokers"); // 켜짐 여부는 그대로다
    }
}
