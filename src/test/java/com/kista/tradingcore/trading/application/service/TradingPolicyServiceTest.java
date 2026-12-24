package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.Broker;
import com.kista.tradingcore.broker.domain.model.BrokerSettings;
import com.kista.tradingcore.trading.domain.model.StrategyCreationSettings;
import com.kista.shared.kernel.StrategyDefaults;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.trading.domain.model.TradingPolicySettings;
import com.kista.tradingcore.trading.adapter.out.persistence.policy.TradingPolicySettingsStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TradingPolicyServiceTest {

    @Mock TradingPolicySettingsStore settingsStore; // 정책 저장소 대역

    private TradingPolicyService service; // 테스트 대상

    @BeforeEach
    void setUp() {
        service = new TradingPolicyService(settingsStore);
    }

    @Test
    void getPolicy_loadsCurrentSettings() {
        TradingPolicySettings settings = TradingPolicySettings.defaults();
        when(settingsStore.load()).thenReturn(settings);

        assertThat(service.getPolicy()).isEqualTo(settings);
    }

    @Test
    void replacePolicy_savesWholeSettings() {
        TradingPolicySettings settings = withBroker(Broker.TOSS, false);
        when(settingsStore.save(settings)).thenReturn(settings);

        assertThat(service.replacePolicy(settings)).isEqualTo(settings);
        verify(settingsStore).save(settings);
    }

    @Test
    @DisplayName("enabled는 저장된 브로커 설정을 그대로 반환한다 — account BrokerEnabledPort 구현")
    void enabled_delegatesToLoadedSettings() {
        when(settingsStore.load()).thenReturn(withBroker(Broker.TOSS, false));

        assertThat(service.enabled(Broker.TOSS)).isFalse();
        assertThat(service.enabled(Broker.MOCK)).isTrue();
    }

    @Test
    @DisplayName("find()는 전략 타입별 생성 정책을 반환한다 — trading StrategyCreationPolicyPort 구현")
    void find_returnsStrategySettings() {
        when(settingsStore.load()).thenReturn(TradingPolicySettings.defaults());

        Optional<StrategyCreationSettings> result = service.find(StrategyType.INFINITE);

        assertThat(result).isPresent();
        assertThat(result.get().enabled()).isTrue();
        assertThat(result.get().divisionCount().defaultValue()).isEqualTo(StrategyDefaults.DEFAULT_DIVISION_COUNT);
    }

    private static TradingPolicySettings withBroker(Broker broker, boolean enabled) {
        TradingPolicySettings defaults = TradingPolicySettings.defaults();
        Map<Broker, BrokerSettings> brokers = new EnumMap<>(defaults.brokers());
        brokers.put(broker, new BrokerSettings(enabled));
        return new TradingPolicySettings(brokers, defaults.strategies());
    }
}
