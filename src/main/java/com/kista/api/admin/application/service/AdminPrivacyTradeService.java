package com.kista.api.admin.application.service;

import com.kista.api.admin.application.port.output.AuditLogPort;
import com.kista.api.admin.domain.model.PrivacyBaseCreateResult;
import com.kista.api.admin.domain.model.PrivacyBaseUpdateRequest;
import com.kista.api.admin.domain.model.PrivacyOrderAddRequest;
import com.kista.api.admin.domain.model.PrivacyOrderUpdateRequest;
import com.kista.api.admin.domain.model.PrivacyTradeBaseResponse;
import com.kista.shared.contract.privacy.FidaOrderRequest;
import com.kista.tradingcore.privacy.application.port.output.PrivacyTradePort;
import com.kista.tradingcore.privacy.application.service.PrivacyService;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeSaveResult;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.UUID;

// 클래스 레벨 @Transactional을 두지 않는다 — 각 쓰기는 trading-core가 자기 트랜잭션으로 커밋하고, 감사 로그는 그 뒤에 남긴다.
// 관리자 PRIVACY 기준 매매표 수동 보정 — 등록(FIDA 오류 대응)·마스터 필드 수정·개별 주문 가격·수량 수정
@Service
@RequiredArgsConstructor
public class AdminPrivacyTradeService {

    private final PrivacyService privacyService; // FIDA 수신과 같은 등록 경로(멱등·검증)
    private final PrivacyTradePort privacyTradePort; // 기준 매매표 단건 조회·수정
    private final AuditLogPort auditLogPort;

    public PrivacyBaseCreateResult createBase(UUID adminId, FidaOrderRequest command) {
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
        PrivacyTradeBaseResponse updated = PrivacyTradeBaseResponse.from(privacyTradePort.updateBase(baseId, command.toCommand()));
        auditLogPort.log(adminId, "PRIVACY_BASE_UPDATE", "PRIVACY_TRADE_BASE", baseId,
                Map.of("currentCycleStart", command.currentCycleStart().toString(),
                        "currentCycleRealizedPnl", command.currentCycleRealizedPnl().toString(),
                        "holdings", String.valueOf(command.holdings())));
        return updated;
    }

    public PrivacyTradeBaseResponse updateOrder(UUID adminId, UUID baseId, UUID orderId, PrivacyOrderUpdateRequest command) {
        PrivacyTradeBaseResponse updated = PrivacyTradeBaseResponse.from(privacyTradePort.updateOrder(baseId, orderId, command.toCommand()));
        auditLogPort.log(adminId, "PRIVACY_ORDER_UPDATE", "PRIVACY_TRADE_BASE_ORDER", orderId,
                Map.of("baseId", baseId.toString(),
                        "price", command.price().toString(),
                        "quantity", String.valueOf(command.quantity())));
        return updated;
    }

    public PrivacyTradeBaseResponse addOrder(UUID adminId, UUID baseId, PrivacyOrderAddRequest command) {
        PrivacyTradeBaseResponse updated = PrivacyTradeBaseResponse.from(privacyTradePort.addOrder(baseId, command.toCommand()));
        auditLogPort.log(adminId, "PRIVACY_ORDER_ADD", "PRIVACY_TRADE_BASE_ORDER", baseId,
                Map.of("baseId", baseId.toString(),
                        "direction", command.direction().name(),
                        "orderType", command.orderType().name(),
                        "price", command.price().toString(),
                        "quantity", String.valueOf(command.quantity())));
        return updated;
    }

    public PrivacyTradeBaseResponse deleteOrder(UUID adminId, UUID baseId, UUID orderId) {
        PrivacyTradeBaseResponse updated = PrivacyTradeBaseResponse.from(privacyTradePort.deleteOrder(baseId, orderId));
        auditLogPort.log(adminId, "PRIVACY_ORDER_DELETE", "PRIVACY_TRADE_BASE_ORDER", orderId,
                Map.of("baseId", baseId.toString()));
        return updated;
    }
}
