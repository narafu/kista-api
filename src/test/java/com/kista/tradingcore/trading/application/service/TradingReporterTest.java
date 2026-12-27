package com.kista.tradingcore.trading.application.service;

import static org.mockito.Mockito.never;
import com.kista.shared.platform.time.TimeZones;
import java.time.Clock;
import com.kista.tradingcore.trading.adapter.out.persistence.TradingBatchRunStore;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.tradingcore.trading.application.event.TradingReportReadyEvent;
import com.kista.tradingcore.broker.domain.model.BrokerAccountRef;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import com.kista.tradingcore.broker.domain.model.Execution;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.trading.domain.model.BatchContext;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.trading.domain.model.TradingUserProfile;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.broker.domain.model.CancelInstruction;
import com.kista.tradingcore.broker.domain.model.CancelOutcome;
import com.kista.tradingcore.broker.application.port.output.BrokerOrderCorrectionPort;
import com.kista.tradingcore.broker.application.port.output.ExecutionPort;
import com.kista.tradingcore.support.TradingFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static com.kista.tradingcore.support.TradingFixtures.anOrder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.*;
import com.kista.shared.kernel.StrategyType;

@ExtendWith(MockitoExtension.class)
class TradingReporterTest {
    @Mock ExecutionPort executionPort;
    @Mock OrderStore orderStore;
    @Mock ApplicationEventPublisher eventPublisher;
    @Mock CyclePositionPersistor cyclePositionPersistor;
    @Mock BrokerOrderCorrectionPort brokerOrderPort;
    @Mock TradingBatchRunStore batchRunStore;
    TradingReporter reporter;

    static final LocalDate TODAY = LocalDate.of(2026, 7, 9);
    static final BigDecimal CLOSE = new BigDecimal("22.00");

    static final TradingAccount ACCOUNT = TradingFixtures.tradingAccount(UUID.randomUUID(), UUID.randomUUID());
    static final BrokerAccountRef ACCOUNT_REF = ACCOUNT.brokerRef();
    static final Strategy STRATEGY = aStrategy().accountId(ACCOUNT.id()).build();
    static final StrategyCycle CYCLE = aStrategyCycle()
            .strategyId(STRATEGY.id())
            .strategyVersionId(UUID.randomUUID())
            .startAmount(new BigDecimal("1000.00"))
            .startDate(TODAY)
            .build();
    static final TradingUserProfile USER = TradingFixtures.tradingUserProfile(ACCOUNT.userId());
    static final BatchContext CTX = new BatchContext(STRATEGY, CYCLE, ACCOUNT, USER);
    static final AccountBalance BALANCE = new AccountBalance(10, new BigDecimal("20.00"), new BigDecimal("1000.00"));

    static final CyclePosition LEDGER = aCyclePosition().strategyCycleId(CYCLE.id()).build(); // 잔고를 읽은 원장 행

    // 취소 검증 테스트 중 Toss 시나리오용 계좌
    static final TradingAccount TOSS_ACCOUNT = TradingFixtures.tossTradingAccount(UUID.randomUUID(), UUID.randomUUID());
    static final BrokerAccountRef TOSS_ACCOUNT_REF = TOSS_ACCOUNT.brokerRef();
    static final Strategy TOSS_STRATEGY = aStrategy().accountId(TOSS_ACCOUNT.id()).build();
    static final StrategyCycle TOSS_CYCLE = aStrategyCycle()
            .strategyId(TOSS_STRATEGY.id())
            .strategyVersionId(UUID.randomUUID())
            .startAmount(new BigDecimal("1000.00"))
            .startDate(TODAY)
            .build();
    static final TradingUserProfile TOSS_USER = TradingFixtures.tradingUserProfile(TOSS_ACCOUNT.userId());
    static final BatchContext TOSS_CTX = new BatchContext(TOSS_STRATEGY, TOSS_CYCLE, TOSS_ACCOUNT, TOSS_USER);

    @BeforeEach
    void setUp() {
        lenient().when(brokerOrderPort.cancel(any(), any())).thenReturn(CancelOutcome.CANCELLED); // 기본: 취소 접수
        reporter = new TradingReporter(executionPort, brokerOrderPort, orderStore,
                cyclePositionPersistor, batchRunStore, eventPublisher, Clock.fixed(TODAY.atTime(6, 20).atZone(TimeZones.KST).toInstant(), TimeZones.KST));
    }

    // PLACED 주문 픽스처 — id·externalOrderId 지정 (Toss 계좌/사이클 기준)
    private static Order placedOrder(UUID id, String externalOrderId, int quantity) {
        return anOrder()
                .id(id)
                .accountId(ACCOUNT.id())
                .strategyCycleId(CYCLE.id())
                .tradeDate(TODAY)
                .quantity(BigDecimal.valueOf(quantity))
                .price(new BigDecimal("20.00"))
                .status(OrderStatus.PLACED)
                .externalOrderId(externalOrderId)
                .build();
    }

    // PLACED 주문 픽스처 — Toss 계좌/사이클 기준 (취소 로직 테스트 전용)
    private static Order tossPlacedOrder(UUID id, String externalOrderId, int quantity) {
        return anOrder()
                .id(id)
                .accountId(TOSS_ACCOUNT.id())
                .strategyCycleId(TOSS_CYCLE.id())
                .tradeDate(TODAY)
                .quantity(BigDecimal.valueOf(quantity))
                .price(new BigDecimal("20.00"))
                .status(OrderStatus.PLACED)
                .externalOrderId(externalOrderId)
                .build();
    }

    private static Execution buyExecution(String externalOrderId, int quantity, String price) {
        BigDecimal p = new BigDecimal(price);
        return new Execution(TODAY, StrategyTicker.SOXL, OrderDirection.BUY,
                quantity, p, p.multiply(BigDecimal.valueOf(quantity)), externalOrderId);
    }

    @Test
    void 체결_내역이_없는_PLACED_주문은_CANCELLED_처리된다() {
        UUID unfilledId = UUID.randomUUID();
        UUID filledId = UUID.randomUUID();
        List<Order> orders = List.of(placedOrder(unfilledId, "E-UNFILLED", 5),
                placedOrder(filledId, "E-FILLED", 3));
        when(executionPort.getExecutions(TODAY, TODAY, StrategyTicker.SOXL, ACCOUNT_REF))
                .thenReturn(List.of(buyExecution("E-FILLED", 3, "20.00")));

        reporter.recordAndNotify(TODAY, CTX, BALANCE, CLOSE, orders, null, LEDGER);

        verify(orderStore).markCancelled(unfilledId);
        verify(orderStore).markFilled(filledId, BigDecimal.valueOf(3), new BigDecimal("20.00"), OrderStatus.FILLED);
    }

    @Test
    void 포지션_저장_rotation이_실패해도_체결_상태는_먼저_기록된다() {
        UUID filledId = UUID.randomUUID();
        when(executionPort.getExecutions(TODAY, TODAY, StrategyTicker.SOXL, ACCOUNT_REF))
                .thenReturn(List.of(buyExecution("E-FILLED", 3, "20.00")));
        doThrow(new IllegalStateException("rotation 실패")).when(cyclePositionPersistor)
                .saveCyclePosition(any(), any(), any(), any(), any(), any());

        assertThatThrownBy(() -> reporter.recordAndNotify(TODAY, CTX, BALANCE, CLOSE,
                List.of(placedOrder(filledId, "E-FILLED", 3)), null, LEDGER))
                .isInstanceOf(IllegalStateException.class);

        // 리포트 마커가 이미 찍혀 재개로도 복구되지 않으므로 PLACED로 남지 않아야 한다
        verify(orderStore).markFilled(filledId, BigDecimal.valueOf(3), new BigDecimal("20.00"), OrderStatus.FILLED);
    }

    // 원장 저장(마커 커밋) 뒤의 실패(사이클 재등록·VR 롤오버)는 다시 리포트되지 않는다 — 여기서 안 보내면 그날 체결 알림이 영영 없다
    @Test
    void recordAndNotify_failureAfterLedgerCommit_stillPublishesReport() {
        when(executionPort.getExecutions(TODAY, TODAY, StrategyTicker.SOXL, ACCOUNT_REF))
                .thenReturn(List.of(buyExecution("E-FILLED", 3, "20.00")));
        IllegalStateException cause = new IllegalStateException("rotation 실패");
        doThrow(cause).when(cyclePositionPersistor).saveCyclePosition(any(), any(), any(), any(), any(), any());
        when(batchRunStore.isReported(TODAY, STRATEGY.id())).thenReturn(true);

        assertThatThrownBy(() -> reporter.recordAndNotify(TODAY, CTX, BALANCE, CLOSE,
                List.of(placedOrder(UUID.randomUUID(), "E-FILLED", 3)), null, LEDGER)).isSameAs(cause);

        ArgumentCaptor<TradingReportReadyEvent> event = ArgumentCaptor.forClass(TradingReportReadyEvent.class);
        verify(eventPublisher).publishEvent(event.capture());
        assertThat(event.getValue().report().totalBoughtUsd()).isEqualByComparingTo("60.00");
    }

    // 주식분할을 반영하면서 닫은 날 — 마커는 있지만 체결이 원장에 들어가지 않았으므로 평소 리포트를 보내면 안 된다
    @Test
    void 이미_닫힌_거래일이면_리포트를_보내지_않고_체결이_빠졌다고_알린다() {
        when(executionPort.getExecutions(TODAY, TODAY, StrategyTicker.SOXL, ACCOUNT_REF))
                .thenReturn(List.of(buyExecution("E-FILLED", 3, "20.00")));
        LedgerClosedException cause = new LedgerClosedException("이미 닫힌 거래일입니다.");
        doThrow(cause).when(cyclePositionPersistor).saveCyclePosition(any(), any(), any(), any(), any(), any());
        lenient().when(batchRunStore.isReported(TODAY, STRATEGY.id())).thenReturn(true);

        assertThatThrownBy(() -> reporter.recordAndNotify(TODAY, CTX, BALANCE, CLOSE,
                List.of(placedOrder(UUID.randomUUID(), "E-FILLED", 3)), null, LEDGER)).isSameAs(cause);

        verify(eventPublisher, never()).publishEvent(any(TradingReportReadyEvent.class));
        verify(eventPublisher).publishEvent(new TradingErrorEvent("[체결 원장 미반영] %s SOXL 거래일 %s 매수 $60.00 · 매도 $0.00 — 이미 닫힌 거래일입니다."
                .formatted(ACCOUNT.nickname(), TODAY)));
    }

    // 리포트 발행까지 실패해도 관리자 알림·로그가 보는 예외는 원래 원인이다
    @Test
    void recordAndNotify_reportPublishAlsoFails_keepsOriginalCause() {
        IllegalStateException cause = new IllegalStateException("rotation 실패");
        IllegalStateException markerFailure = new IllegalStateException("마커 조회 실패");
        doThrow(cause).when(cyclePositionPersistor).saveCyclePosition(any(), any(), any(), any(), any(), any());
        when(batchRunStore.isReported(TODAY, STRATEGY.id())).thenThrow(markerFailure);

        assertThatThrownBy(() -> reporter.recordAndNotify(TODAY, CTX, BALANCE, CLOSE, List.of(), null, LEDGER))
                .isSameAs(cause).hasSuppressedException(markerFailure);
    }

    // 원장이 저장되지 않았으면 재시도가 리포트를 보낸다 — 여기서도 보내면 두 번 나간다
    @Test
    void recordAndNotify_failureBeforeLedgerCommit_doesNotPublishReport() {
        when(executionPort.getExecutions(TODAY, TODAY, StrategyTicker.SOXL, ACCOUNT_REF))
                .thenReturn(List.of(buyExecution("E-FILLED", 3, "20.00")));
        doThrow(new IllegalStateException("저장 실패")).when(cyclePositionPersistor)
                .saveCyclePosition(any(), any(), any(), any(), any(), any());

        assertThatThrownBy(() -> reporter.recordAndNotify(TODAY, CTX, BALANCE, CLOSE,
                List.of(placedOrder(UUID.randomUUID(), "E-FILLED", 3)), null, LEDGER)).isInstanceOf(IllegalStateException.class);

        verify(eventPublisher, never()).publishEvent(any(TradingReportReadyEvent.class));
    }

    @Test
    void 부분_체결은_PARTIALLY_FILLED와_가중평균가를_기록한다() {
        UUID orderId = UUID.randomUUID();
        List<Order> orders = List.of(placedOrder(orderId, "E1", 10));
        // 3주 × $20.00 = $60.00 + 2주 × $21.00 = $42.00 → 5주, 가중평균 $102.00/5 = $20.40
        when(executionPort.getExecutions(TODAY, TODAY, StrategyTicker.SOXL, ACCOUNT_REF))
                .thenReturn(List.of(buyExecution("E1", 3, "20.00"), buyExecution("E1", 2, "21.00")));

        reporter.recordAndNotify(TODAY, CTX, BALANCE, CLOSE, orders, null, LEDGER);

        verify(orderStore).markFilled(orderId, BigDecimal.valueOf(5), new BigDecimal("20.40"), OrderStatus.PARTIALLY_FILLED);
    }

    @Test
    void 체결이_전혀_없어도_미체결_PLACED_주문은_CANCELLED_처리된다() {
        // 버그 수정: executions가 비어도 PLACED 주문은 미체결로 간주해 CANCELLED 처리해야 함
        UUID orderId = UUID.randomUUID();
        List<Order> orders = List.of(placedOrder(orderId, "E1", 5));
        when(executionPort.getExecutions(TODAY, TODAY, StrategyTicker.SOXL, ACCOUNT_REF)).thenReturn(List.of());

        reporter.recordAndNotify(TODAY, CTX, BALANCE, CLOSE, orders, null, LEDGER);

        verify(orderStore).markCancelled(orderId);
        verify(orderStore, never()).markFilled(any(), any(BigDecimal.class), any(), any());
    }

    @Test
    void 체결_건별로_SSE_실시간_알림을_발송한다() {
        when(executionPort.getExecutions(TODAY, TODAY, StrategyTicker.SOXL, ACCOUNT_REF))
                .thenReturn(List.of(buyExecution("E1", 3, "20.00"), buyExecution("E2", 2, "21.00")));

        reporter.recordAndNotify(TODAY, CTX, BALANCE, CLOSE,
                List.of(placedOrder(UUID.randomUUID(), "E1", 3), placedOrder(UUID.randomUUID(), "E2", 2)), null, LEDGER);

        ArgumentCaptor<TradingReportReadyEvent> captor = ArgumentCaptor.forClass(TradingReportReadyEvent.class);
        verify(eventPublisher).publishEvent(captor.capture());
        assertThat(captor.getValue().executions()).hasSize(2);
        assertThat(captor.getValue().accountId()).isEqualTo(ACCOUNT.id());
        assertThat(captor.getValue().strategyId()).isEqualTo(STRATEGY.id());
    }

    // 저장된 포지션의 보유수량 캡처
    private BigDecimal savedHoldings() {
        ArgumentCaptor<AccountBalance> c = ArgumentCaptor.forClass(AccountBalance.class);
        verify(cyclePositionPersistor).saveCyclePosition(eq(TODAY), c.capture(), eq(CTX), eq(CLOSE), isNull(), same(LEDGER));
        return c.getValue().holdings();
    }

    @Test
    void INFINITE_외부_체결은_원장에_반영하지_않는다() {
        // 자기 주문 A1(3주) + 사용자 앱 직접 매매 EXT9(5주)
        when(executionPort.getExecutions(TODAY, TODAY, StrategyTicker.SOXL, ACCOUNT_REF))
                .thenReturn(List.of(buyExecution("A1", 3, "20.00"), buyExecution("EXT9", 5, "20.00")));

        reporter.recordAndNotify(TODAY, CTX, BALANCE, CLOSE, List.of(placedOrder(UUID.randomUUID(), "A1", 3)), null, LEDGER);

        assertThat(savedHoldings()).isEqualByComparingTo("13");
        // 리포트 알림도 필터된 체결로만 만든다
        ArgumentCaptor<TradingReportReadyEvent> ev = ArgumentCaptor.forClass(TradingReportReadyEvent.class);
        verify(eventPublisher).publishEvent(ev.capture());
        assertThat(ev.getValue().executions()).singleElement().satisfies(l -> assertThat(l.quantity()).isEqualTo(3));
        assertThat(ev.getValue().report().totalBoughtUsd()).isEqualByComparingTo("60.00");
    }

    @Test
    void 보정_leg_주문_체결은_반영한다() {
        Order correction = placedOrder(UUID.randomUUID(), "C1", 2).withLeg("INFINITE_CORRECTION_01");
        when(executionPort.getExecutions(TODAY, TODAY, StrategyTicker.SOXL, ACCOUNT_REF))
                .thenReturn(List.of(buyExecution("C1", 2, "20.00")));

        reporter.recordAndNotify(TODAY, CTX, BALANCE, CLOSE, List.of(correction), null, LEDGER);

        assertThat(savedHoldings()).isEqualByComparingTo("12");
    }

    @Test
    void 당일_취소된_자기_주문의_부분_체결은_원장에_반영한다() {
        // mainOrders엔 없고(CANCELLED) 같은 주문번호 체결 2주가 조회에 남아 있다
        Order cancelled = anOrder()
                .accountId(ACCOUNT.id())
                .strategyCycleId(CYCLE.id())
                .tradeDate(TODAY)
                .orderType(OrderType.LIMIT)
                .timing(OrderTiming.AT_OPEN)
                .quantity(BigDecimal.valueOf(5))
                .price(new BigDecimal("20.00"))
                .status(OrderStatus.CANCELLED)
                .externalOrderId("X1")
                .build();
        when(orderStore.findCancelledByCycleAndDate(CYCLE.id(), TODAY)).thenReturn(List.of(cancelled));
        when(executionPort.getExecutions(TODAY, TODAY, StrategyTicker.SOXL, ACCOUNT_REF))
                .thenReturn(List.of(buyExecution("X1", 2, "20.00")));

        reporter.recordAndNotify(TODAY, CTX, BALANCE, CLOSE, List.of(), null, LEDGER);

        assertThat(savedHoldings()).isEqualByComparingTo("12");
        // 원금 집계(filled_quantity > 0)도 같은 체결을 보도록 상태는 CANCELLED 유지한 채 체결분 기록
        verify(orderStore).markFilled(cancelled.id(), BigDecimal.valueOf(2), new BigDecimal("20.00"), OrderStatus.CANCELLED);
    }

    @Test
    void 리포트_재개로_mainOrders에_섞인_취소_주문도_CANCELLED를_유지한다() {
        // 재개 경로는 상태 무관 당일 주문을 mainOrders로 넘기므로 같은 취소 주문이 양쪽에 들어온다
        Order cancelled = anOrder()
                .accountId(ACCOUNT.id())
                .strategyCycleId(CYCLE.id())
                .tradeDate(TODAY)
                .orderType(OrderType.LIMIT)
                .timing(OrderTiming.AT_OPEN)
                .quantity(BigDecimal.valueOf(5))
                .price(new BigDecimal("20.00"))
                .status(OrderStatus.CANCELLED)
                .externalOrderId("X1")
                .build();
        when(orderStore.findCancelledByCycleAndDate(CYCLE.id(), TODAY)).thenReturn(List.of(cancelled));
        when(executionPort.getExecutions(TODAY, TODAY, StrategyTicker.SOXL, ACCOUNT_REF))
                .thenReturn(List.of(buyExecution("X1", 2, "20.00")));

        reporter.recordAndNotify(TODAY, CTX, BALANCE, CLOSE, List.of(cancelled), null, LEDGER);

        assertThat(savedHoldings()).isEqualByComparingTo("12");
        verify(orderStore).markFilled(cancelled.id(), BigDecimal.valueOf(2), new BigDecimal("20.00"), OrderStatus.CANCELLED);
        verify(orderStore, never()).markFilled(eq(cancelled.id()), any(), any(), eq(OrderStatus.PARTIALLY_FILLED));
    }

    @Test
    void 수동_체결_보정_FILLED_주문의_같은_번호_체결은_이중_반영하지_않는다() {
        // filledManual(FILLED·UNKNOWN_LEG)은 CANCELLED 조회에 안 잡히고 mainOrders에도 없다 → 필터로 제외
        when(executionPort.getExecutions(TODAY, TODAY, StrategyTicker.SOXL, ACCOUNT_REF))
                .thenReturn(List.of(buyExecution("M1", 4, "20.00")));

        reporter.recordAndNotify(TODAY, CTX, BALANCE, CLOSE, List.of(), null, LEDGER);

        assertThat(savedHoldings()).isEqualByComparingTo("10");
    }

    @Test
    void 체결_없는_자기_주문은_원장_불변() {
        when(executionPort.getExecutions(TODAY, TODAY, StrategyTicker.SOXL, ACCOUNT_REF)).thenReturn(List.of());

        reporter.recordAndNotify(TODAY, CTX, BALANCE, CLOSE, List.of(placedOrder(UUID.randomUUID(), "A1", 3)), null, LEDGER);

        assertThat(savedHoldings()).isEqualByComparingTo("10");
    }

    @Test
    void 개장배치_AT_OPEN_자기주문_체결도_반영한다() {
        // 개장 배치에서 선접수된 주문(prePlaced)도 mainOrders에 합쳐져 들어온다
        Order open = anOrder()
                .accountId(ACCOUNT.id())
                .strategyCycleId(CYCLE.id())
                .tradeDate(TODAY)
                .timing(OrderTiming.AT_OPEN)
                .quantity(BigDecimal.valueOf(4))
                .price(new BigDecimal("20.00"))
                .status(OrderStatus.PLACED)
                .externalOrderId("O1")
                .build();
        when(executionPort.getExecutions(TODAY, TODAY, StrategyTicker.SOXL, ACCOUNT_REF))
                .thenReturn(List.of(buyExecution("O1", 4, "20.00")));

        reporter.recordAndNotify(TODAY, CTX, BALANCE, CLOSE, List.of(open), null, LEDGER);

        assertThat(savedHoldings()).isEqualByComparingTo("14");
    }

    @Test
    void DCA_원장은_자기주문_체결로_갱신되고_deposit도_차감된다() {
        // 같은 계좌·티커의 외부 체결("S-9")이 조회에 섞여 들어와도 자기 주문 BUY 3주만 원장에 반영
        Strategy dcaStrategy = aStrategy().accountId(ACCOUNT.id()).type(StrategyType.DCA).build();
        BatchContext dcaCtx = new BatchContext(dcaStrategy, CYCLE, ACCOUNT, USER);
        List<Order> orders = List.of(placedOrder(UUID.randomUUID(), "B-1", 3));
        Execution foreignSell = new Execution(TODAY, StrategyTicker.SOXL, OrderDirection.SELL,
                2, new BigDecimal("21.00"), new BigDecimal("42.00"), "S-9");
        when(executionPort.getExecutions(TODAY, TODAY, StrategyTicker.SOXL, ACCOUNT_REF))
                .thenReturn(List.of(buyExecution("B-1", 3, "20.00"), foreignSell));

        reporter.recordAndNotify(TODAY, dcaCtx, BALANCE, CLOSE, orders, null, LEDGER);

        // 10주@20 + 3주@20 → 13주@20, DCA도 시드를 점유해 예수금 1000에서 매수 60이 빠진다
        ArgumentCaptor<AccountBalance> balanceCaptor = ArgumentCaptor.forClass(AccountBalance.class);
        verify(cyclePositionPersistor).saveCyclePosition(eq(TODAY), balanceCaptor.capture(), eq(dcaCtx), eq(CLOSE), isNull(), same(LEDGER));
        assertThat(balanceCaptor.getValue().wholeShares()).isEqualTo(13);
        assertThat(balanceCaptor.getValue().avgPrice()).isEqualByComparingTo("20.00");
        assertThat(balanceCaptor.getValue().deposit()).isEqualByComparingTo("940.00");
        // 리포트 이벤트는 자기 주문 BUY 3주 1건뿐
        ArgumentCaptor<TradingReportReadyEvent> eventCaptor = ArgumentCaptor.forClass(TradingReportReadyEvent.class);
        verify(eventPublisher).publishEvent(eventCaptor.capture());
        assertThat(eventCaptor.getValue().executions()).singleElement()
                .satisfies(leg -> assertThat(leg.direction()).isEqualTo(OrderDirection.BUY));
        assertThat(eventCaptor.getValue().strategyId()).isEqualTo(dcaStrategy.id());
    }

    @Test
    void 시드를_점유하는_전략은_deposit을_유지한다() {
        when(executionPort.getExecutions(TODAY, TODAY, StrategyTicker.SOXL, ACCOUNT_REF)).thenReturn(List.of());

        reporter.recordAndNotify(TODAY, CTX, BALANCE, CLOSE, List.of(), null, LEDGER);

        ArgumentCaptor<AccountBalance> balanceCaptor = ArgumentCaptor.forClass(AccountBalance.class);
        verify(cyclePositionPersistor).saveCyclePosition(eq(TODAY), balanceCaptor.capture(), eq(CTX), eq(CLOSE), isNull(), same(LEDGER));
        assertThat(balanceCaptor.getValue().deposit()).isEqualByComparingTo("1000.00");
    }

    @Test
    void 마감_리포트는_체결_조회_전에_Toss_잔여_PLACED_주문을_취소한다() {
        UUID orderId = UUID.randomUUID();
        Order order = tossPlacedOrder(orderId, "E1", 5);
        when(executionPort.getExecutions(TODAY, TODAY, StrategyTicker.SOXL, TOSS_ACCOUNT_REF)).thenReturn(List.of());

        reporter.recordAndNotify(TODAY, TOSS_CTX, BALANCE, CLOSE, List.of(order), null, LEDGER);

        InOrder inOrder = inOrder(brokerOrderPort, executionPort);
        inOrder.verify(brokerOrderPort).cancel(new CancelInstruction(order.ticker(), order.externalOrderId()), TOSS_ACCOUNT_REF);
        inOrder.verify(executionPort).getExecutions(TODAY, TODAY, StrategyTicker.SOXL, TOSS_ACCOUNT_REF);
    }

    @Test
    void Toss_취소_실패는_격리되고_관리자_알림으로_표면화되며_체결조회는_계속된다() {
        UUID orderId = UUID.randomUUID();
        Order order = tossPlacedOrder(orderId, "E1", 5);
        doThrow(new RuntimeException("이미 체결된 주문")).when(brokerOrderPort).cancel(new CancelInstruction(order.ticker(), order.externalOrderId()), TOSS_ACCOUNT_REF);
        when(executionPort.getExecutions(TODAY, TODAY, StrategyTicker.SOXL, TOSS_ACCOUNT_REF))
                .thenReturn(List.of(buyExecution("E1", 5, "20.00")));

        reporter.recordAndNotify(TODAY, TOSS_CTX, BALANCE, CLOSE, List.of(order), null, LEDGER);

        verify(eventPublisher).publishEvent(any(TradingErrorEvent.class));
        verify(orderStore).markFilled(orderId, BigDecimal.valueOf(5), new BigDecimal("20.00"), OrderStatus.FILLED);
    }

    @Test
    void Toss_취소가_이미체결로_반환되면_관리자_알림없이_체결로_기록된다() {
        UUID orderId = UUID.randomUUID();
        Order order = tossPlacedOrder(orderId, "E1", 5);
        doReturn(CancelOutcome.ALREADY_FILLED).when(brokerOrderPort).cancel(new CancelInstruction(order.ticker(), order.externalOrderId()), TOSS_ACCOUNT_REF);
        when(executionPort.getExecutions(TODAY, TODAY, StrategyTicker.SOXL, TOSS_ACCOUNT_REF))
                .thenReturn(List.of(buyExecution("E1", 5, "20.00")));

        reporter.recordAndNotify(TODAY, TOSS_CTX, BALANCE, CLOSE, List.of(order), null, LEDGER);

        verify(eventPublisher, never()).publishEvent(any(TradingErrorEvent.class));
        verify(orderStore).markFilled(orderId, BigDecimal.valueOf(5), new BigDecimal("20.00"), OrderStatus.FILLED);
    }

    // 체결 내역 반영이 늦은 경우 — 미체결로 확정하지 않고 실패시켜 재시도가 이어받는다
    @Test
    void 이미_체결됐다는_주문이_체결_내역에_없으면_아무것도_기록하지_않고_실패한다() {
        Order order = tossPlacedOrder(UUID.randomUUID(), "E1", 5);
        doReturn(CancelOutcome.ALREADY_FILLED).when(brokerOrderPort).cancel(new CancelInstruction(order.ticker(), order.externalOrderId()), TOSS_ACCOUNT_REF);
        when(executionPort.getExecutions(TODAY, TODAY, StrategyTicker.SOXL, TOSS_ACCOUNT_REF)).thenReturn(List.of());

        assertThatThrownBy(() -> reporter.recordAndNotify(TODAY, TOSS_CTX, BALANCE, CLOSE, List.of(order), null, LEDGER))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("E1");

        verify(orderStore, never()).markCancelled(any());
        verifyNoInteractions(cyclePositionPersistor);
    }

    // 금액 0으로 원장에 반영하면 평단·예수금이 어긋난다 — 사용자가 앱에서 낸 남의 주문은 보지 않는다
    @Test
    void 자기_주문의_체결_금액이_없으면_기록하지_않고_실패하고_남의_주문은_무시한다() {
        Order order = tossPlacedOrder(UUID.randomUUID(), "E1", 5);
        when(executionPort.getExecutions(TODAY, TODAY, StrategyTicker.SOXL, TOSS_ACCOUNT_REF))
                .thenReturn(List.of(buyExecution("E1", 5, "0")))
                .thenReturn(List.of(buyExecution("E1", 5, "20.00"), buyExecution("외부", 1, "0")));

        assertThatThrownBy(() -> reporter.recordAndNotify(TODAY, TOSS_CTX, BALANCE, CLOSE, List.of(order), null, LEDGER))
                .isInstanceOf(IllegalStateException.class);
        verifyNoInteractions(cyclePositionPersistor);

        reporter.recordAndNotify(TODAY, TOSS_CTX, BALANCE, CLOSE, List.of(order), null, LEDGER);
        verify(orderStore).markFilled(order.id(), BigDecimal.valueOf(5), new BigDecimal("20.00"), OrderStatus.FILLED);
    }

    @Test
    void 토스_계좌도_잔여_PLACED_주문을_취소한다() {
        UUID orderId = UUID.randomUUID();
        Order order = placedOrder(orderId, "E1", 5);
        when(executionPort.getExecutions(TODAY, TODAY, StrategyTicker.SOXL, ACCOUNT_REF)).thenReturn(List.of());

        reporter.recordAndNotify(TODAY, CTX, BALANCE, CLOSE, List.of(order), null, LEDGER);

        verify(brokerOrderPort).cancel(new CancelInstruction(order.ticker(), order.externalOrderId()), ACCOUNT_REF);
    }

    @Test
    void 토스_취소가_이미취소_경합이면_관리자_알림없이_넘어간다() {
        UUID orderId = UUID.randomUUID();
        Order order = placedOrder(orderId, "E1", 5);
        doReturn(CancelOutcome.ALREADY_CANCELED)
                .when(brokerOrderPort).cancel(new CancelInstruction(order.ticker(), order.externalOrderId()), ACCOUNT_REF);
        when(executionPort.getExecutions(TODAY, TODAY, StrategyTicker.SOXL, ACCOUNT_REF)).thenReturn(List.of());

        reporter.recordAndNotify(TODAY, CTX, BALANCE, CLOSE, List.of(order), null, LEDGER);

        verify(eventPublisher, never()).publishEvent(any(TradingErrorEvent.class));
    }

    @Test
    void 리포트_시점_SUBMITTING_잔류는_관리자에게_리포트_제외를_알린다() {
        // 접수 결과 불명 주문은 체결 매칭에서 빠져 포지션이 어긋날 수 있다 — 런북 정정 대상임을 알린다
        Order leftover = placedOrder(UUID.randomUUID(), null, 2);
        when(orderStore.findSubmittingByCycleAndDate(CTX.currentCycle().id(), TODAY))
                .thenReturn(List.of(new com.kista.tradingcore.trading.domain.model.SubmittingOrder(leftover, java.time.Instant.now())));
        when(executionPort.getExecutions(TODAY, TODAY, StrategyTicker.SOXL, ACCOUNT_REF)).thenReturn(List.of());

        reporter.recordAndNotify(TODAY, CTX, BALANCE, CLOSE, List.of(), null, LEDGER);

        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingErrorEvent tee
                && tee.message().contains("리포트 제외") && tee.message().contains(leftover.id().toString())));
    }

    // 지난 거래일 재리포트 — 만료된 주문을 취소하지 않는다(일자별 채번이라 같은 번호의 오늘 주문을 취소할 수 있다)
    @Test
    void recordAndNotify_pastTradeDate_doesNotCancelOrders() {
        reporter.recordAndNotify(TODAY.minusDays(1), CTX, BALANCE, CLOSE, List.of(placedOrder(UUID.randomUUID(), "E-PAST", 3)), null, LEDGER);

        verify(brokerOrderPort, never()).cancel(any(), any());
    }

    // 같은 KST 날짜라도 미국 날짜가 바뀐 뒤(다음 거래일 개장 22:30 이후 포함)의 재시도는 취소하지 않는다 — 같은 번호의 새 주문을 취소할 수 있다
    @Test
    void recordAndNotify_afterUsDateRollover_doesNotCancelOrders() {
        TradingReporter evening = new TradingReporter(executionPort, brokerOrderPort, orderStore, cyclePositionPersistor, batchRunStore, eventPublisher,
                Clock.fixed(TODAY.atTime(22, 35).atZone(TimeZones.KST).toInstant(), TimeZones.KST));

        evening.recordAndNotify(TODAY, CTX, BALANCE, CLOSE, List.of(placedOrder(UUID.randomUUID(), "E-LATE", 3)), null, LEDGER);

        verify(brokerOrderPort, never()).cancel(any(), any());
    }
}
