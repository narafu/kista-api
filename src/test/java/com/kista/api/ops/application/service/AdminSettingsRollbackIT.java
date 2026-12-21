package com.kista.api.ops.application.service;

import com.kista.api.ops.application.port.output.AuditLogPort;
import com.kista.api.ops.domain.model.RuntimeSettings;
import com.kista.api.ops.domain.model.RuntimeSettingsBundle;
import com.kista.shared.kernel.Broker;
import com.kista.tradingcore.broker.domain.model.BrokerSettings;
import com.kista.tradingcore.trading.domain.model.TradingPolicySettings;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

// 매매 정책·가입 승인 설정·감사 기록은 한 트랜잭션이다 — 마지막 단계인 감사 기록이 실패하면 앞의 둘도 되돌아간다
@Tag("integration")
@SpringBootTest
@ActiveProfiles("test")
@Execution(ExecutionMode.SAME_THREAD) // 실 DB
class AdminSettingsRollbackIT {

    @Autowired AdminSettingsService service;
    @MockitoBean AuditLogPort auditLogPort;

    private RuntimeSettingsBundle before; // 시작 시점 설정

    @BeforeEach
    void setUp() {
        before = service.getSettings();
    }

    // 롤백이 깨졌을 때만 원래 설정으로 되돌린다 — 다른 IT가 뒤집힌 설정을 보지 않게 한다
    @AfterEach
    void tearDown() {
        reset(auditLogPort);
        if (!service.getSettings().equals(before)) service.updateSettings(UUID.randomUUID(), before, true);
    }

    @Test
    void 감사_기록이_실패하면_정책과_승인_설정을_모두_되돌린다() {
        doThrow(new IllegalStateException("감사 저장 실패")).when(auditLogPort).log(any(), any(), any(), any(), any());

        assertThatThrownBy(() -> service.updateSettings(UUID.randomUUID(), flipped(before), true)).hasMessage("감사 저장 실패");

        RuntimeSettingsBundle after = service.getSettings();
        assertThat(after.runtime().approvalRequired()).isEqualTo(before.runtime().approvalRequired());
        assertThat(after.tradingPolicy().brokerEnabled(Broker.MERITZ)).isEqualTo(before.tradingPolicy().brokerEnabled(Broker.MERITZ));
    }

    // 승인 설정과 증권사 허용을 하나씩 뒤집은 요청
    private static RuntimeSettingsBundle flipped(RuntimeSettingsBundle before) {
        TradingPolicySettings policy = before.tradingPolicy();
        Map<Broker, BrokerSettings> brokers = new EnumMap<>(policy.brokers());
        brokers.put(Broker.MERITZ, new BrokerSettings(!policy.brokerEnabled(Broker.MERITZ)));
        return new RuntimeSettingsBundle(
                new RuntimeSettings(!before.runtime().approvalRequired(), before.runtime().benchmarks()),
                new TradingPolicySettings(brokers, policy.strategies()));
    }
}
