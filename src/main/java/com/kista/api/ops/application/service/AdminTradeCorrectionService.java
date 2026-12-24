package com.kista.api.ops.application.service;

import com.kista.api.ops.adapter.out.persistence.audit.AuditLogStore;
import com.kista.api.ops.domain.model.TradeCorrectionRequest;
import com.kista.api.ops.domain.model.TradeCorrectionResponse;
import com.kista.tradingcore.trading.application.service.ManualTradeCorrectionService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

// 관리자 수동 체결 보정 — 실제 로직은 trading-core ManualTradeCorrectionService, 여기는 요청/응답 전달 + 감사 로그.
// 보정과 감사 기록을 한 트랜잭션으로 묶는다 — 감사 기록이 실패하면 보정도 되돌려 "기록 없는 원장 변경"을 남기지 않는다(AdminService와 같은 기준)
@Service
@RequiredArgsConstructor
@Transactional
public class AdminTradeCorrectionService {

    private static final String AUDIT_ACTION = "TRADE_MANUAL_CORRECTION"; // 감사 로그 액션 코드

    private final ManualTradeCorrectionService manualTradeCorrectionService; // 보정 로직(trading-core)
    private final AuditLogStore auditLogStore;

    public TradeCorrectionResponse correctManualFills(UUID adminId, TradeCorrectionRequest command) {
        TradeCorrectionResponse result = TradeCorrectionResponse.from(
                manualTradeCorrectionService.correctManualFills(command.toCommand()));

        auditLogStore.log(adminId, AUDIT_ACTION, "STRATEGY", result.strategyId(),
                Map.of(
                        "userId", result.userId().toString(),
                        "accountId", result.accountId().toString(),
                        "fills", result.processedCount(),
                        "fillDetails", command.fills().stream().map(AdminTradeCorrectionService::auditFill).toList(),
                        "cycleEnded", result.cycleEnded()
                ));

        return result;
    }

    // 체결 명세 1건의 감사 기록 — 메모·외부 주문번호는 선택값이라 있을 때만 담는다(Map.of는 null 불가)
    private static Map<String, Object> auditFill(TradeCorrectionRequest.Fill fill) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("tradeDate", fill.tradeDate().toString());
        entry.put("direction", fill.direction().name());
        entry.put("quantity", fill.quantity());
        entry.put("price", fill.price());
        if (fill.externalOrderId() != null) entry.put("externalOrderId", fill.externalOrderId());
        if (fill.memo() != null) entry.put("memo", fill.memo());
        return entry;
    }
}
