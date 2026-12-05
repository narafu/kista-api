package com.kista.api.admin.application.service;

import com.kista.api.admin.application.port.output.AuditLogPort;
import com.kista.api.admin.domain.model.RuntimeSettings;
import com.kista.api.admin.domain.model.RuntimeSettingsBundle;
import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.trading.domain.model.TradingPolicySettings;
import com.kista.tradingcore.trading.application.service.TradingPolicyService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

// 관리자 설정 화면의 조합 서비스 — root 소유 설정(RuntimeSettingsService, 트랜잭션)과 trading-core 소유 정책
// (TradingPolicyService, 직접 호출)을 한 묶음으로 읽고 쓴다.
// 트랜잭션을 걸지 않는다: trading 정책 쓰기와 root 설정 쓰기를 한 트랜잭션으로 묶지 않기 위해서다. 갱신 순서는
// trading 정책 → root 설정이며 후자가 실패하면 정책만 바뀐 부분 반영이 남는다 — PUT은 멱등이라 관리자가 재시도하면 수렴한다.
@Service
@RequiredArgsConstructor
public class AdminSettingsService {

    private final RuntimeSettingsService runtimeSettingsService; // root 소유 설정 트랜잭션 경계
    private final TradingPolicyService tradingPolicyService; // trading-core 소유 정책 위임 (직접 호출)
    private final AuditLogPort auditLogPort; // 관리자 설정 변경 감사 로그 포트

    // 관리자 런타임 설정 조회 — root 설정 + trading-core 정책 묶음
    public RuntimeSettingsBundle getSettings() {
        return new RuntimeSettingsBundle(runtimeSettingsService.load(), tradingPolicyService.getPolicy());
    }

    // benchmarksProvided=false면 요청에서 benchmarks가 생략된 것으로 보고 기존 값을 유지한다.
    // trading-core 정책 → root 설정 순으로 반영하며 트랜잭션이 갈려 있어 원자적이지 않다.
    public RuntimeSettingsBundle updateSettings(UUID adminId, RuntimeSettingsBundle settings, boolean benchmarksProvided) {
        // 정책 소유자(trading-core)에 먼저 반영 — 거절(400)되면 root 설정은 손대지 않는다
        TradingPolicySettings previousPolicy = tradingPolicyService.getPolicy();
        TradingPolicySettings savedPolicy = tradingPolicyService.replacePolicy(settings.tradingPolicy());
        RuntimeSettingsService.Updated runtime = runtimeSettingsService.update(settings.runtime(), benchmarksProvided);
        auditLogPort.log(adminId, "RUNTIME_SETTINGS_UPDATE", "RUNTIME_SETTINGS", null,
                diff(runtime.previous(), runtime.saved(), previousPolicy, savedPolicy));
        return new RuntimeSettingsBundle(runtime.saved(), savedPolicy);
    }

    // approvalRequired 외에 브로커·전략 활성화 상태 변경도 감사 로그에서 추적 가능하도록 diff만 담는다.
    private static Map<String, Object> diff(RuntimeSettings previous, RuntimeSettings saved,
                                            TradingPolicySettings previousPolicy, TradingPolicySettings savedPolicy) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("approvalRequired", saved.approvalRequired());
        Map<String, Boolean> brokerChanges = new LinkedHashMap<>();
        for (Broker broker : Broker.values()) {
            boolean before = previousPolicy.brokerEnabled(broker);
            boolean after = savedPolicy.brokerEnabled(broker);
            if (before != after) brokerChanges.put(broker.name(), after);
        }
        if (!brokerChanges.isEmpty()) payload.put("brokers", brokerChanges);
        Map<String, Boolean> strategyChanges = new LinkedHashMap<>();
        for (StrategyType type : StrategyType.values()) {
            boolean before = previousPolicy.strategy(type).enabled();
            boolean after = savedPolicy.strategy(type).enabled();
            if (before != after) strategyChanges.put(type.name(), after);
        }
        if (!strategyChanges.isEmpty()) payload.put("strategies", strategyChanges);
        return payload;
    }
}
