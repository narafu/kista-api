package com.kista.api.ops.application.service;

import com.kista.tradingcore.trading.domain.model.StrategyCreationSettings;
import com.kista.api.ops.application.port.output.AuditLogPort;
import com.kista.api.ops.domain.model.RuntimeSettings;
import com.kista.api.ops.domain.model.RuntimeSettingsBundle;
import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.trading.domain.model.TradingPolicySettings;
import com.kista.tradingcore.trading.application.service.TradingPolicyService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

// 관리자 설정 화면의 조합 서비스 — root 소유 설정(RuntimeSettingsService)과 trading-core 소유 정책
// (TradingPolicyService, 같은 프로세스·같은 DataSource라 직접 호출)을 한 묶음으로 읽고 쓴다.
// 갱신은 정책·root 설정·감사 기록을 한 트랜잭션으로 묶는다 — 어느 하나가 실패하면 모두 되돌려 반쪽 반영을 남기지 않는다
@Service
@RequiredArgsConstructor
@Transactional
public class AdminSettingsService {

    private final RuntimeSettingsService runtimeSettingsService; // root 소유 설정 트랜잭션 경계
    private final TradingPolicyService tradingPolicyService; // trading-core 소유 정책 위임 (직접 호출)
    private final AuditLogPort auditLogPort; // 관리자 설정 변경 감사 로그 포트

    // 관리자 런타임 설정 조회 — root 설정 + trading-core 정책 묶음
    @Transactional(readOnly = true)
    public RuntimeSettingsBundle getSettings() {
        return new RuntimeSettingsBundle(runtimeSettingsService.load(), tradingPolicyService.getPolicy());
    }

    // benchmarksProvided=false면 요청에서 benchmarks가 생략된 것으로 보고 기존 값을 유지한다.
    // trading-core 정책 → root 설정 → 감사 기록 순으로 반영한다(한 트랜잭션).
    public RuntimeSettingsBundle updateSettings(UUID adminId, RuntimeSettingsBundle settings, boolean benchmarksProvided) {
        // 정책 소유자(trading-core)에 먼저 반영 — 거절(400)되면 root 설정은 손대지 않는다
        TradingPolicySettings previousPolicy = tradingPolicyService.getPolicy();
        TradingPolicySettings savedPolicy = tradingPolicyService.replacePolicy(settings.tradingPolicy());
        RuntimeSettingsService.Updated runtime = runtimeSettingsService.update(settings.runtime(), benchmarksProvided);
        auditLogPort.log(adminId, "RUNTIME_SETTINGS_UPDATE", "RUNTIME_SETTINGS", null,
                diff(runtime.previous(), runtime.saved(), previousPolicy, savedPolicy));
        return new RuntimeSettingsBundle(runtime.saved(), savedPolicy);
    }

    // 바뀐 것만 담는다(approvalRequired는 항상) — 켜짐 여부는 새 값만, 전략 생성 옵션·벤치마크는 이전·이후 값을 함께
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
        Map<String, Object> strategySettingChanges = new LinkedHashMap<>();
        for (StrategyType type : StrategyType.values()) {
            StrategyCreationSettings before = previousPolicy.strategy(type);
            StrategyCreationSettings after = savedPolicy.strategy(type);
            if (!before.equals(after)) strategySettingChanges.put(type.name(), beforeAfter(before, after));
        }
        if (!strategySettingChanges.isEmpty()) payload.put("strategySettings", strategySettingChanges);
        if (!previous.benchmarks().equals(saved.benchmarks())) {
            payload.put("benchmarks", beforeAfter(previous.benchmarks(), saved.benchmarks()));
        }
        return payload;
    }

    private static Map<String, Object> beforeAfter(Object before, Object after) {
        Map<String, Object> change = new LinkedHashMap<>();
        change.put("before", before);
        change.put("after", after);
        return change;
    }
}
