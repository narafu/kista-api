package com.kista.api.ops.application.service;

import com.kista.api.benchmark.domain.model.EtfBenchmarkSymbol;
import java.util.List;
import com.kista.tradingcore.trading.domain.model.StrategyFieldSettings;
import com.kista.tradingcore.trading.domain.model.StrategyCreationSettings;
import com.kista.shared.kernel.StrategyType;
import com.kista.api.ops.domain.model.BenchmarkFieldSettings;
import com.kista.api.ops.domain.model.BenchmarkSettings;
import com.kista.api.ops.application.port.output.AuditLogPort;
import com.kista.tradingcore.trading.application.service.TradingPolicyService;
import com.kista.api.ops.domain.model.RuntimeSettings;
import com.kista.api.ops.domain.model.RuntimeSettingsBundle;
import com.kista.shared.kernel.Broker;
import com.kista.tradingcore.broker.domain.model.BrokerSettings;
import com.kista.tradingcore.trading.domain.model.TradingPolicySettings;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminSettingsServiceTest {

    @Mock TradingPolicyService tradingPolicyService; // trading-core 정책 위임 대역
    @Mock AuditLogPort auditLogPort; // 감사 로그 대역
    private final RuntimeSettingsService runtimeSettingsService = mock(RuntimeSettingsService.class); // root 설정 트랜잭션 경계 대역

    private AdminSettingsService service; // 테스트 대상

    @BeforeEach
    void setUp() {
        service = new AdminSettingsService(runtimeSettingsService, tradingPolicyService, auditLogPort);
    }

    @Test
    void getSettings_combinesRootSettingsAndTradingPolicy() {
        RuntimeSettings runtime = new RuntimeSettings(false, null);
        TradingPolicySettings policy = withBroker(Broker.TOSS, false);
        when(runtimeSettingsService.load()).thenReturn(runtime);
        when(tradingPolicyService.getPolicy()).thenReturn(policy);

        RuntimeSettingsBundle bundle = service.getSettings();

        assertThat(bundle.runtime()).isEqualTo(runtime);
        assertThat(bundle.tradingPolicy()).isEqualTo(policy);
    }

    @Test
    void updateSettings_replacesTradingPolicyBeforeRootAndLogsCombinedDiff() {
        UUID adminId = UUID.randomUUID();
        RuntimeSettings previousRuntime = RuntimeSettings.defaults();
        RuntimeSettings requestedRuntime = new RuntimeSettings(false, previousRuntime.benchmarks());
        TradingPolicySettings previousPolicy = TradingPolicySettings.defaults();
        TradingPolicySettings requestedPolicy = withBroker(Broker.TOSS, false);
        when(tradingPolicyService.getPolicy()).thenReturn(previousPolicy);
        when(tradingPolicyService.replacePolicy(requestedPolicy)).thenReturn(requestedPolicy);
        when(runtimeSettingsService.update(requestedRuntime, true))
                .thenReturn(new RuntimeSettingsService.Updated(previousRuntime, requestedRuntime));

        RuntimeSettingsBundle saved = service.updateSettings(adminId,
                new RuntimeSettingsBundle(requestedRuntime, requestedPolicy), true);

        assertThat(saved.runtime()).isEqualTo(requestedRuntime);
        assertThat(saved.tradingPolicy()).isEqualTo(requestedPolicy);
        // 정책 소유자(trading-core) 반영이 root 저장보다 먼저 — 거절되면 root를 건드리지 않기 위한 순서
        InOrder order = inOrder(tradingPolicyService, runtimeSettingsService);
        order.verify(tradingPolicyService).replacePolicy(requestedPolicy);
        order.verify(runtimeSettingsService).update(requestedRuntime, true);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
        verify(auditLogPort).log(eq(adminId), eq("RUNTIME_SETTINGS_UPDATE"), eq("RUNTIME_SETTINGS"), isNull(), payload.capture());
        assertThat(payload.getValue()).containsEntry("approvalRequired", false);
        assertThat(payload.getValue()).containsEntry("brokers", Map.of("TOSS", false));
        assertThat(payload.getValue()).doesNotContainKey("strategies");
    }

    @Test
    void updateSettings_whenTradingPolicyRejected_leavesRootSettingsUntouched() {
        UUID adminId = UUID.randomUUID();
        RuntimeSettingsBundle requested = RuntimeSettingsBundle.defaults();
        when(tradingPolicyService.getPolicy()).thenReturn(TradingPolicySettings.defaults());
        when(tradingPolicyService.replacePolicy(any())).thenThrow(new IllegalArgumentException("정책 거절"));

        assertThatThrownBy(() -> service.updateSettings(adminId, requested, true))
                .isInstanceOf(IllegalArgumentException.class);

        verify(runtimeSettingsService, never()).update(any(), anyBoolean());
        verifyNoInteractions(auditLogPort);
    }

    private static TradingPolicySettings withBroker(Broker broker, boolean enabled) {
        TradingPolicySettings defaults = TradingPolicySettings.defaults();
        Map<Broker, BrokerSettings> brokers = new EnumMap<>(defaults.brokers());
        brokers.put(broker, new BrokerSettings(enabled));
        return new TradingPolicySettings(brokers, defaults.strategies());
    }

    @Test
    void updateSettings_logsBeforeAndAfterOfStrategyOptionsAndBenchmarks() {
        RuntimeSettings previousRuntime = RuntimeSettings.defaults();
        BenchmarkSettings qqqOnly = new BenchmarkSettings(new BenchmarkFieldSettings<>(
                List.of(EtfBenchmarkSymbol.QQQ), EtfBenchmarkSymbol.QQQ));
        RuntimeSettings requestedRuntime = previousRuntime.withBenchmarks(qqqOnly);
        TradingPolicySettings previousPolicy = TradingPolicySettings.defaults();
        StrategyCreationSettings before = previousPolicy.strategy(StrategyType.INFINITE);
        StrategyCreationSettings after = new StrategyCreationSettings(before.enabled(), before.ticker(),
                new StrategyFieldSettings<>(false, List.of(40), 40), null, null, null);
        Map<StrategyType, StrategyCreationSettings> strategies = new EnumMap<>(previousPolicy.strategies());
        strategies.put(StrategyType.INFINITE, after);
        TradingPolicySettings requestedPolicy = new TradingPolicySettings(previousPolicy.brokers(), strategies);
        when(tradingPolicyService.getPolicy()).thenReturn(previousPolicy);
        when(tradingPolicyService.replacePolicy(requestedPolicy)).thenReturn(requestedPolicy);
        when(runtimeSettingsService.update(requestedRuntime, true))
                .thenReturn(new RuntimeSettingsService.Updated(previousRuntime, requestedRuntime));

        service.updateSettings(UUID.randomUUID(), new RuntimeSettingsBundle(requestedRuntime, requestedPolicy), true);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
        verify(auditLogPort).log(any(), any(), any(), isNull(), payload.capture());
        assertThat(payload.getValue())
                .containsEntry("strategySettings", Map.of("INFINITE", Map.of("before", before, "after", after)))
                .containsEntry("benchmarks", Map.of("before", previousRuntime.benchmarks(), "after", qqqOnly))
                .doesNotContainKeys("strategies", "brokers"); // 켜짐 여부는 그대로다
    }
}
