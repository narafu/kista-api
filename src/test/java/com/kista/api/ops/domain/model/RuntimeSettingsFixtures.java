package com.kista.api.ops.domain.model;

import com.kista.shared.kernel.Broker;
import com.kista.tradingcore.broker.domain.model.BrokerSettings;

import java.util.EnumMap;
import java.util.Map;

// 기본 설정에서 한 항목만 바꾼 런타임 설정
public final class RuntimeSettingsFixtures {

    private RuntimeSettingsFixtures() {}

    public static RuntimeSettings withApproval(RuntimeSettings base, boolean approvalRequired) {
        return new RuntimeSettings(new RuntimeSettings.Auth(approvalRequired), base.brokers(), base.strategies(), base.benchmarks());
    }

    public static RuntimeSettings withBroker(RuntimeSettings base, Broker broker, boolean enabled) {
        Map<Broker, BrokerSettings> brokers = new EnumMap<>(base.brokers());
        brokers.put(broker, new BrokerSettings(enabled));
        return new RuntimeSettings(base.auth(), brokers, base.strategies(), base.benchmarks());
    }
}
