package com.kista.api.ops.application.service;

import com.kista.api.ops.application.port.output.AuditLogPort;
import com.kista.api.ops.domain.model.PrivacyBaseCreateResult;
import com.kista.api.ops.domain.model.PrivacyBaseUpdateRequest;
import com.kista.api.ops.domain.model.PrivacyOrderAddRequest;
import com.kista.api.ops.domain.model.PrivacyOrderUpdateRequest;
import com.kista.api.ops.domain.model.PrivacyTradeBaseResponse;
import com.kista.shared.contract.privacy.FidaOrderRequest;
import com.kista.tradingcore.privacy.application.port.output.PrivacyTradePort;
import com.kista.tradingcore.privacy.application.service.PrivacyService;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeSaveResult;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

// 관리자 PRIVACY 기준 매매표 수동 보정 — 등록(FIDA 오류 대응)·마스터 필드 수정·개별 주문 가격·수량 수정.
// 보정과 감사 기록을 한 트랜잭션으로 묶는다 — 수정 결과가 기준표 규칙에 어긋나거나 감사 기록이 실패하면 함께 되돌린다
@Service
@RequiredArgsConstructor
@Transactional
public class AdminPrivacyTradeService {

    private final PrivacyService privacyService; // FIDA 수신과 같은 등록 경로(멱등·검증)
    private final PrivacyTradePort privacyTradePort; // 기준 매매표 단건 조회
    private final AuditLogPort auditLogPort;

    public PrivacyBaseCreateResult createBase(UUID adminId, FidaOrderRequest command) {
        requireSameBoundsAsEdit(command);
        // FIDA 수신 경로를 그대로 재사용 — 같은 (releaseDate, ticker)에 내용이 다르면 PrivacyTradeConflictException(409)
        PrivacyTradeSaveResult saved = privacyService.executeFidaOrder(command);
        // 응답엔 주문 명세 id가 필요해 저장 뒤 전체 view를 재조회한다
        PrivacyBaseCreateResult result = new PrivacyBaseCreateResult(
                PrivacyTradeBaseResponse.from(privacyTradePort.findByIdOrThrow(saved.id())), saved.created());
        auditLogPort.log(adminId, "PRIVACY_BASE_CREATE", "PRIVACY_TRADE_BASE", result.view().id(),
                Map.of("releaseDate", command.releaseDate().toString(),
                        "ticker", command.ticker().name(),
                        "created", String.valueOf(result.created())));
        return result;
    }

    public PrivacyTradeBaseResponse updateBase(UUID adminId, UUID baseId, PrivacyBaseUpdateRequest command) {
        PrivacyTradeBaseResponse updated = PrivacyTradeBaseResponse.from(privacyService.updateBase(baseId, command.toCommand()));
        auditLogPort.log(adminId, "PRIVACY_BASE_UPDATE", "PRIVACY_TRADE_BASE", baseId,
                Map.of("currentCycleStart", command.currentCycleStart().toString(),
                        "currentCycleRealizedPnl", command.currentCycleRealizedPnl().toString(),
                        "holdings", String.valueOf(command.holdings())));
        return updated;
    }

    public PrivacyTradeBaseResponse updateOrder(UUID adminId, UUID baseId, UUID orderId, PrivacyOrderUpdateRequest command) {
        PrivacyTradeBaseResponse updated = PrivacyTradeBaseResponse.from(privacyService.updateOrder(baseId, orderId, command.toCommand()));
        auditLogPort.log(adminId, "PRIVACY_ORDER_UPDATE", "PRIVACY_TRADE_BASE_ORDER", orderId,
                Map.of("baseId", baseId.toString(),
                        "price", command.price().toString(),
                        "quantity", String.valueOf(command.quantity())));
        return updated;
    }

    public PrivacyTradeBaseResponse addOrder(UUID adminId, UUID baseId, PrivacyOrderAddRequest command) {
        PrivacyTradeBaseResponse updated = PrivacyTradeBaseResponse.from(privacyService.addOrder(baseId, command.toCommand()));
        auditLogPort.log(adminId, "PRIVACY_ORDER_ADD", "PRIVACY_TRADE_BASE", baseId, // 새 주문 id는 응답에서만 알 수 있어 대상은 기준표
                Map.of("baseId", baseId.toString(),
                        "direction", command.direction().name(),
                        "orderType", command.orderType().name(),
                        "price", command.price().toString(),
                        "quantity", String.valueOf(command.quantity())));
        return updated;
    }

    public PrivacyTradeBaseResponse deleteOrder(UUID adminId, UUID baseId, UUID orderId) {
        PrivacyTradeBaseResponse updated = PrivacyTradeBaseResponse.from(privacyService.deleteOrder(baseId, orderId));
        auditLogPort.log(adminId, "PRIVACY_ORDER_DELETE", "PRIVACY_TRADE_BASE_ORDER", orderId,
                Map.of("baseId", baseId.toString()));
        return updated;
    }

    // 관리자 등록은 FIDA와 같은 요청 계약(FidaOrderRequest)을 쓰지만, 값의 하한은 관리자 수정 요청과 맞춘다
    // (평단가·주문 가격은 0보다 커야 하고 주문 수량은 있으면 양수). FIDA 수신 경로는 바꾸지 않는다
    private static void requireSameBoundsAsEdit(FidaOrderRequest command) {
        if (command.avgPrice() != null && command.avgPrice().signum() <= 0) {
            throw new IllegalArgumentException("평단가는 0보다 커야 합니다.");
        }
        for (FidaOrderRequest.PlannedOrder order : command.orders()) {
            if (order.price().compareTo(BigDecimal.ZERO) <= 0) {
                throw new IllegalArgumentException("주문 가격은 0보다 커야 합니다.");
            }
            if (order.quantity() != null && order.quantity() <= 0) {
                throw new IllegalArgumentException("주문 수량은 0보다 커야 합니다.");
            }
        }
    }
}
