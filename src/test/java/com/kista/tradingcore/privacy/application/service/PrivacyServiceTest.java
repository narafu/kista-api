package com.kista.tradingcore.privacy.application.service;

import com.kista.shared.contract.privacy.FidaOrderRequest;
import com.kista.tradingcore.privacy.domain.model.FidaOrderCommand;
import com.kista.tradingcore.privacy.domain.model.FidaPlannedOrder;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeSaveResult;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBaseView;
import com.kista.tradingcore.privacy.domain.model.PrivacyOrderUpdateCommand;
import com.kista.tradingcore.privacy.domain.model.PrivacyOrderAddCommand;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeValidationReport;
import com.kista.tradingcore.privacy.application.event.PrivacyAlertRaisedEvent;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.privacy.application.port.output.PrivacyTradePort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class PrivacyServiceTest {

    @Mock PrivacyTradePort privacyTradePort;
    @Mock ApplicationEventPublisher eventPublisher;
    @Mock PrivacyTradeValidationService validationService;

    @InjectMocks
    PrivacyService sut;

    @org.junit.jupiter.api.BeforeEach
    void setUp() {
        org.mockito.Mockito.lenient()
                .when(validationService.inspect(any(FidaOrderCommand.class)))
                .thenReturn(report());
    }

    // 검증 리포트 생성 헬퍼 — issue 0~N개
    private static PrivacyTradeValidationReport report(PrivacyTradeValidationReport.Issue... issues) {
        return new PrivacyTradeValidationReport(List.of(issues));
    }

    @Test
    void executeFidaOrder_delegates_to_privacyTradePort() {
        UUID baseId = UUID.randomUUID();
        LocalDate receivedDate = LocalDate.now(); // FIDA 송신값 (KST 발행일 원본)
        FidaOrderCommand req = new FidaOrderCommand(
                receivedDate, StrategyTicker.SOXL, new BigDecimal("500.00"),
                BigDecimal.ZERO, new BigDecimal("25.50"), 10, List.of());

        when(privacyTradePort.saveBaseWithOrders(any())).thenReturn(new PrivacyTradeSaveResult(baseId, true));

        PrivacyTradeSaveResult result = sut.executeFidaOrder(req);

        assertThat(result.id()).isEqualTo(baseId);
        assertThat(result.created()).isTrue();
        // FIDA 수신 날짜(KST 발행일)가 변환 없이 그대로 port에 전달된다
        verify(privacyTradePort).saveBaseWithOrders(
                argThat(r -> r.releaseDate().equals(receivedDate)));
    }

    @Test
    void executeFidaOrder_request는_command로_매핑해_같은_경로로_저장한다() {
        UUID baseId = UUID.randomUUID();
        LocalDate date = LocalDate.now();
        FidaOrderRequest req = new FidaOrderRequest(date, StrategyTicker.SOXL, new BigDecimal("500.00"),
                BigDecimal.ZERO, null, 3,
                List.of(new FidaOrderRequest.PlannedOrder(OrderDirection.SELL, OrderType.LOC, null, new BigDecimal("30.00"))));
        when(privacyTradePort.saveBaseWithOrders(any())).thenReturn(new PrivacyTradeSaveResult(baseId, false));

        PrivacyTradeSaveResult result = sut.executeFidaOrder(req);

        assertThat(result.created()).isFalse();
        verify(privacyTradePort).saveBaseWithOrders(new FidaOrderCommand(date, StrategyTicker.SOXL, new BigDecimal("500.00"),
                BigDecimal.ZERO, null, 3,
                List.of(new FidaPlannedOrder(OrderDirection.SELL, OrderType.LOC, null, new BigDecimal("30.00")))));
    }

    @Test
    void executeFidaOrder_returns_existing_when_not_created() {
        UUID baseId = UUID.randomUUID();
        FidaOrderCommand req = new FidaOrderCommand(
                LocalDate.now(), StrategyTicker.SOXL, new BigDecimal("500.00"),
                BigDecimal.ZERO, new BigDecimal("25.50"), 10, List.of());

        when(privacyTradePort.saveBaseWithOrders(any())).thenReturn(new PrivacyTradeSaveResult(baseId, false));

        PrivacyTradeSaveResult result = sut.executeFidaOrder(req);

        assertThat(result.created()).isFalse();
    }

    @Test
    void executeFidaOrder_warnsWhenSellIsMissingButStillSaves() {
        UUID baseId = UUID.randomUUID();
        FidaOrderCommand req = new FidaOrderCommand(
                LocalDate.of(2026, 6, 30), StrategyTicker.SOXL, new BigDecimal("500.00"),
                BigDecimal.ZERO, new BigDecimal("25.50"), 4,
                List.of(
                        new FidaPlannedOrder(OrderDirection.BUY, OrderType.LIMIT, 2, new BigDecimal("234.46")),
                        new FidaPlannedOrder(OrderDirection.BUY, OrderType.LIMIT, 2, new BigDecimal("233.84"))));

        when(validationService.inspect(any(FidaOrderCommand.class)))
                .thenReturn(report(new PrivacyTradeValidationReport.Issue(PrivacyTradeValidationReport.Severity.WARNING, "MISSING_SELL", "SELL 주문이 없습니다")));
        when(privacyTradePort.saveBaseWithOrders(any())).thenReturn(new PrivacyTradeSaveResult(baseId, true));

        PrivacyTradeSaveResult result = sut.executeFidaOrder(req);

        assertThat(result.id()).isEqualTo(baseId);
        verify(eventPublisher).publishEvent(argThat((PrivacyAlertRaisedEvent p) ->
                p.severity() == PrivacyAlertRaisedEvent.Severity.WARNING
                        && p.message().contains("MISSING_SELL")));
        verify(privacyTradePort).saveBaseWithOrders(any());
    }

    @Test
    void executeFidaOrder_rejectsWhenExplicitSellExceedsHoldings() {
        FidaOrderCommand req = new FidaOrderCommand(
                LocalDate.of(2026, 6, 30), StrategyTicker.SOXL, new BigDecimal("500.00"),
                BigDecimal.ZERO, new BigDecimal("25.50"), 2,
                List.of(new FidaPlannedOrder(OrderDirection.SELL, OrderType.LIMIT, 4, new BigDecimal("236.54"))));

        when(validationService.inspect(any(FidaOrderCommand.class)))
                .thenReturn(report(new PrivacyTradeValidationReport.Issue(PrivacyTradeValidationReport.Severity.BLOCKING, "EXPLICIT_SELL_EXCEEDS_HOLDINGS", "매도 수량 초과")));

        assertThatThrownBy(() -> sut.executeFidaOrder(req))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("매도 수량 초과"); // 응답 detail엔 내부 코드를 싣지 않는다(관리자 알림에만)

        verify(eventPublisher).publishEvent(argThat((PrivacyAlertRaisedEvent p) ->
                p.severity() == PrivacyAlertRaisedEvent.Severity.BLOCKING
                        && p.message().contains("[FIDA]")
                        && p.message().contains("EXPLICIT_SELL_EXCEEDS_HOLDINGS")));
        verify(privacyTradePort, never()).saveBaseWithOrders(any());
    }

    // ── 관리자 수동 보정: 수정 결과 전체를 기준표 규칙으로 검사 ──

    private static PrivacyTradeBaseView editedView() {
        return new PrivacyTradeBaseView(UUID.randomUUID(), LocalDate.of(2026, 6, 10), "SOXL",
                new BigDecimal("30.00"), BigDecimal.ZERO, null, 5, List.of());
    }

    @Test
    void updateOrder_수정_결과에_차단_사유가_있으면_IAE로_되돌린다() {
        UUID baseId = UUID.randomUUID(), orderId = UUID.randomUUID();
        PrivacyTradeBaseView edited = editedView();
        PrivacyOrderUpdateCommand command = new PrivacyOrderUpdateCommand(new BigDecimal("31.00"), 9);
        when(privacyTradePort.updateOrder(baseId, orderId, command)).thenReturn(edited);
        when(validationService.inspect(edited)).thenReturn(report(new PrivacyTradeValidationReport.Issue(
                PrivacyTradeValidationReport.Severity.BLOCKING, "EXPLICIT_SELL_EXCEEDS_HOLDINGS", "매도 수량 합계가 보유 수량을 넘습니다.")));

        assertThatThrownBy(() -> sut.updateOrder(baseId, orderId, command))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("매도 수량 합계가 보유 수량을 넘습니다.");
    }

    @Test
    void addOrder_경고만_있으면_수정_결과를_돌려준다() {
        UUID baseId = UUID.randomUUID();
        PrivacyTradeBaseView edited = editedView();
        PrivacyOrderAddCommand command = new PrivacyOrderAddCommand(OrderDirection.BUY, OrderType.LOC, new BigDecimal("29.00"), 1);
        when(privacyTradePort.addOrder(baseId, command)).thenReturn(edited);
        when(validationService.inspect(edited)).thenReturn(report(new PrivacyTradeValidationReport.Issue(
                PrivacyTradeValidationReport.Severity.WARNING, "MISSING_SELL", "보유가 있는데 매도 주문이 없습니다.")));

        assertThat(sut.addOrder(baseId, command)).isSameAs(edited);
        verify(eventPublisher, never()).publishEvent(any(Object.class)); // 관리자 수정 경고는 알림을 보내지 않는다
    }

    @Test
    void executeFidaOrder_경고는_저장한_뒤에_알리고_저장이_실패하면_알리지_않는다() {
        FidaOrderCommand req = new FidaOrderCommand(
                LocalDate.of(2026, 6, 30), StrategyTicker.SOXL, new BigDecimal("500.00"),
                BigDecimal.ZERO, new BigDecimal("25.50"), 4, List.of());
        when(validationService.inspect(any(FidaOrderCommand.class)))
                .thenReturn(report(new PrivacyTradeValidationReport.Issue(PrivacyTradeValidationReport.Severity.WARNING, "MISSING_SELL", "SELL 주문이 없습니다")));
        when(privacyTradePort.saveBaseWithOrders(any())).thenThrow(new IllegalStateException("저장 실패"));

        assertThatThrownBy(() -> sut.executeFidaOrder(req)).hasMessage("저장 실패");

        verify(eventPublisher, never()).publishEvent(any(PrivacyAlertRaisedEvent.class));
    }
}
