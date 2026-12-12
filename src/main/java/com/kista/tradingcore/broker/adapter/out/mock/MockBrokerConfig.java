package com.kista.tradingcore.broker.adapter.out.mock;

import com.kista.shared.kernel.Broker;
import com.kista.tradingcore.broker.application.port.output.BrokerCapabilities;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
class MockBrokerConfig {

    // 모의계좌 공통 포트 묶음 — MockBrokerAdapter 하나가 6개 포트를 모두 구현한다
    @Bean
    BrokerCapabilities mockCapabilities(MockBrokerAdapter adapter) {
        return new BrokerCapabilities(Broker.MOCK, adapter, adapter, adapter, adapter, adapter, adapter);
    }
}
