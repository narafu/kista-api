package com.kista.tradingcore.privacy.application.service;

import com.kista.shared.contract.privacy.FidaOrderRequest;
import com.kista.tradingcore.privacy.application.event.PrivacyAlertRaisedEvent;
import com.kista.tradingcore.privacy.application.port.output.PrivacyTradePort;
import com.kista.tradingcore.privacy.domain.model.FidaOrderCommand;
import com.kista.tradingcore.privacy.domain.model.FidaPlannedOrder;
import com.kista.tradingcore.privacy.domain.model.PrivacyBaseUpdateCommand;
import com.kista.tradingcore.privacy.domain.model.PrivacyOrderAddCommand;
import com.kista.tradingcore.privacy.domain.model.PrivacyOrderUpdateCommand;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBaseView;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeSaveResult;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeValidationReport;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.modulith.NamedInterface;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Slf4j
@NamedInterface("api") // admin 수동 등록이 직접 호출한다
@Service
@RequiredArgsConstructor
public class PrivacyService {

    private final PrivacyTradePort privacyTradePort;
    private final PrivacyTradeValidationService validationService;
    private final ApplicationEventPublisher eventPublisher;

    // FIDA 요청 contract → 도메인 command 변환 후 실행 — FidaOrderController와 admin 수동 등록이 같은 매핑을 쓴다.
    // command 생성자 검증(IllegalArgumentException)은 그대로 발동해 400이 된다
    public PrivacyTradeSaveResult executeFidaOrder(FidaOrderRequest r) {
        List<FidaPlannedOrder> orders = r.orders() == null ? null : r.orders().stream()
                .map(o -> new FidaPlannedOrder(o.direction(), o.orderType(), o.quantity(), o.price()))
                .toList();
        return executeFidaOrder(new FidaOrderCommand(r.releaseDate(), r.ticker(), r.currentCycleStart(),
                r.currentCycleRealizedPnl(), r.avgPrice(), r.holdings(), orders));
    }

    // FIDA 주문 수신 처리 — 멱등 (같은 날짜+종목 동일 내용이면 200, 다른 내용이면 PrivacyTradeConflictException→409)
    public PrivacyTradeSaveResult executeFidaOrder(FidaOrderCommand command) {
        // FIDA 수신값은 KST 발행일 원본 — 변환 없이 그대로 검증·저장 (release_date는 거래일이 아님)
        PrivacyTradeValidationReport report = validationService.inspect(command);
        if (report.hasBlockingIssues()) {
            log.error("[FIDA] 기준 매매표 저장 차단: {}", report.summary());
            // 관리자 알림은 PrivacyAlertNotifier가 이벤트로 구독 — 발행 후 예외를 던져 저장을 차단한다(순서 고정)
            eventPublisher.publishEvent(new PrivacyAlertRaisedEvent(PrivacyAlertRaisedEvent.Severity.BLOCKING, "[FIDA] " + report.summary()));
            throw new IllegalArgumentException(report.blockingMessage());
        }
        PrivacyTradeSaveResult result = privacyTradePort.saveBaseWithOrders(command);
        if (report.hasIssues()) {
            // 경고는 저장한 뒤에 알린다 — 알림 실패가 저장을 막지 않고, 저장되지 않은 기준표의 경고도 보내지 않는다
            eventPublisher.publishEvent(new PrivacyAlertRaisedEvent(
                    PrivacyAlertRaisedEvent.Severity.WARNING, "[PRIVACY] 기준 매매표 경고: " + report.summary()));
        }
        return result;
    }

    // ── 관리자 수동 보정 — 수정 결과 전체를 FIDA 저장과 같은 규칙으로 검사하고, 차단 사유가 있으면 되돌린다(400) ──
    // 경고(매도 계획 없음 등)는 관리자가 의도한 보정일 수 있어 막지 않는다 — 장전 가드가 그날 다시 본다

    @Transactional
    public PrivacyTradeBaseView updateBase(UUID baseId, PrivacyBaseUpdateCommand command) {
        return requireValid(privacyTradePort.updateBase(baseId, command));
    }

    @Transactional
    public PrivacyTradeBaseView updateOrder(UUID baseId, UUID orderId, PrivacyOrderUpdateCommand command) {
        return requireValid(privacyTradePort.updateOrder(baseId, orderId, command));
    }

    @Transactional
    public PrivacyTradeBaseView addOrder(UUID baseId, PrivacyOrderAddCommand command) {
        return requireValid(privacyTradePort.addOrder(baseId, command));
    }

    @Transactional
    public PrivacyTradeBaseView deleteOrder(UUID baseId, UUID orderId) {
        return requireValid(privacyTradePort.deleteOrder(baseId, orderId));
    }

    // 예외로 트랜잭션을 되돌려 수정이 저장되지 않는다
    private PrivacyTradeBaseView requireValid(PrivacyTradeBaseView edited) {
        PrivacyTradeValidationReport report = validationService.inspect(edited);
        if (report.hasBlockingIssues()) {
            log.warn("[PRIVACY] 관리자 수정 차단: baseId={}, {}", edited.id(), report.summary());
            throw new IllegalArgumentException(report.blockingMessage());
        }
        return edited;
    }
}
