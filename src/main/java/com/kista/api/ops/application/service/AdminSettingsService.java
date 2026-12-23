package com.kista.api.ops.application.service;

import com.kista.api.ops.application.port.output.AuditLogPort;
import com.kista.api.ops.domain.model.AuditAction;
import com.kista.api.ops.domain.model.RuntimeSettings;
import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.StrategyType;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

// 관리자 설정 화면 — 설정 교체와 감사 기록을 한 트랜잭션으로 묶는다(감사 기록이 실패하면 설정도 되돌린다)
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional
public class AdminSettingsService {

    private final RuntimeSettingsService runtimeSettingsService; // 런타임 설정 트랜잭션 경계
    private final AuditLogPort auditLogPort; // 관리자 설정 변경 감사 로그 포트

    // 관리자 런타임 설정 조회
    @Transactional(readOnly = true)
    public RuntimeSettings getSettings() {
        return runtimeSettingsService.load();
    }

    // benchmarksProvided=false면 요청에서 benchmarks가 생략된 것으로 보고 기존 값을 유지한다.
    public RuntimeSettings updateSettings(UUID adminId, RuntimeSettings settings, boolean benchmarksProvided) {
        RuntimeSettingsService.Updated updated = runtimeSettingsService.update(settings, benchmarksProvided);
        Map<String, Object> changes = diff(updated.previous(), updated.saved());
        auditLogPort.log(adminId, AuditAction.RUNTIME_SETTINGS_UPDATE, null, changes);
        log.info("런타임 설정 교체: adminId={}, 변경={}", adminId, changes);
        return updated.saved();
    }

    // approvalRequired 외에 브로커·전략 활성화 상태 변경도 감사 로그에서 추적 가능하도록 diff만 담는다.
    private static Map<String, Object> diff(RuntimeSettings previous, RuntimeSettings saved) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("approvalRequired", saved.approvalRequired());
        Map<String, Boolean> brokerChanges = new LinkedHashMap<>();
        for (Broker broker : Broker.values()) {
            boolean after = saved.brokerEnabled(broker);
            if (previous.brokerEnabled(broker) != after) brokerChanges.put(broker.name(), after);
        }
        if (!brokerChanges.isEmpty()) payload.put("brokers", brokerChanges);
        Map<String, Boolean> strategyChanges = new LinkedHashMap<>();
        for (StrategyType type : StrategyType.values()) {
            boolean after = saved.strategy(type).enabled();
            if (previous.strategy(type).enabled() != after) strategyChanges.put(type.name(), after);
        }
        if (!strategyChanges.isEmpty()) payload.put("strategies", strategyChanges);
        return payload;
    }
}
