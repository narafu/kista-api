package com.kista.api.admin.application.service;

import com.kista.api.admin.application.port.output.AuditLogPort;
import com.kista.api.admin.domain.model.TradeCorrectionRequest;
import com.kista.api.admin.domain.model.TradeCorrectionResponse;
import com.kista.tradingcore.trading.application.service.ManualTradeCorrectionService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

// 관리자 수동 체결 보정 — 실제 로직은 trading-core ManualTradeCorrectionService(자체 @Transactional), 여기는 요청/응답 전달 + 커밋 뒤 감사 로그만 담당.
// 감사 로그를 보정 트랜잭션과 묶지 않으므로 이 서비스에 @Transactional을 두지 않는다
@Service
@RequiredArgsConstructor
public class AdminTradeCorrectionService {

    private static final String AUDIT_ACTION = "TRADE_MANUAL_CORRECTION"; // 감사 로그 액션 코드

    private final ManualTradeCorrectionService manualTradeCorrectionService; // 보정 로직(trading-core)
    private final AuditLogPort auditLogPort;

    public TradeCorrectionResponse correctManualFills(UUID adminId, TradeCorrectionRequest command) {
        TradeCorrectionResponse result = TradeCorrectionResponse.from(
                manualTradeCorrectionService.correctManualFills(command.toCommand()));

        auditLogPort.log(adminId, AUDIT_ACTION, "STRATEGY", result.strategyId(),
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
