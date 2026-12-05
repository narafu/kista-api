package com.kista.api.admin.application.service;

import com.kista.tradingcore.trading.application.service.TradingPolicyService;
import com.kista.api.admin.domain.model.RuntimeSettings;
import com.kista.api.admin.domain.model.RuntimeSettingsBundle;
import com.kista.shared.kernel.Broker;
import com.kista.tradingcore.broker.domain.model.BrokerSettings;
import com.kista.tradingcore.trading.domain.model.TradingPolicySettings;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.EnumMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RuntimeConfigServiceTest {

    @Mock TradingPolicyService tradingPolicyService; // trading-core 정책 위임 대역
    private final RuntimeSettingsService runtimeSettingsService = mock(RuntimeSettingsService.class); // root 설정 대역

    private RuntimeConfigService service; // 테스트 대상

    @BeforeEach
    void setUp() {
        service = new RuntimeConfigService(runtimeSettingsService, tradingPolicyService);
        when(runtimeSettingsService.load()).thenReturn(new RuntimeSettings(false, null));
    }

    @Test
    void getSettings_combinesRootSettingsAndTradingPolicy() {
        Map<Broker, BrokerSettings> brokers = new EnumMap<>(TradingPolicySettings.defaults().brokers());
        brokers.put(Broker.TOSS, new BrokerSettings(false));
        TradingPolicySettings policy = new TradingPolicySettings(brokers, TradingPolicySettings.defaults().strategies());
        when(tradingPolicyService.getPolicy()).thenReturn(policy);

        RuntimeSettingsBundle bundle = service.getSettings();

        assertThat(bundle.runtime().approvalRequired()).isFalse();
        assertThat(bundle.tradingPolicy()).isEqualTo(policy);
    }
}
