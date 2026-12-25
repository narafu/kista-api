package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.tradingcore.broker.domain.model.BrokerAccountRef;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.OrderStateConflictException;
import com.kista.tradingcore.broker.domain.model.CancelInstruction;
import com.kista.tradingcore.broker.domain.model.CancelOutcome;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.model.InfinitePosition;
import com.kista.tradingcore.matching.domain.model.PlanState;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.matching.domain.model.VrPosition;
import com.kista.tradingcore.trading.application.event.InsufficientBalanceEvent;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import com.kista.tradingcore.trading.application.event.TradingProblemEvent;
import com.kista.shared.kernel.DcaSkipReason;
import com.kista.tradingcore.matching.domain.strategy.DcaCycleOrderStrategy;
import com.kista.tradingcore.support.StubBrokerApiException;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.domain.model.MarketSessionTimes;
import org.mockito.InOrder;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.broker.application.port.output.BrokerOrderCorrectionPort;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.broker.domain.model.OrderInstruction;
import com.kista.tradingcore.broker.domain.model.OrderResult;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import com.kista.tradingcore.matching.domain.strategy.InfiniteCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.PrivacyCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.VrCycleOrderStrategy;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.*;
import com.kista.shared.kernel.StrategyType;
import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static com.kista.tradingcore.support.TradingFixtures.anAccount;
import static com.kista.tradingcore.support.TradingFixtures.anOrder;

// PLANNED → 증권사 접수 → PLACED 마킹 흐름과 가격 보정 호출 조건(currentPrice/position 둘 다 있을 때만) 검증
@ExtendWith(MockitoExtension.class)
@DisplayName("TradingOrderExecutor 단위 테스트")
class TradingOrderExecutorTest {

    @Mock OrderStore orderStore;
    @Mock BrokerOrderCorrectionPort brokerPort;
    @Mock BuyOrderPriceCapper buyOrderPriceCapper;
    @Mock ApplicationEventPublisher eventPublisher;
    @Mock StrategyLedgerBudget ledgerBudget;
    @Mock OrderSubmissionReconciler reconciler;
    @Mock DcaExecutionRecorder dcaRecorder;
    @Mock MarketCalendarPort marketCalendarPort;

    static final LocalDate TODAY = LocalDate.now();

    static final TradingAccount ACCOUNT = TradingAccount.from(anAccount().build());

    static final BrokerAccountRef ACCOUNT_REF = ACCOUNT.brokerRef();

    static final UUID STRATEGY_CYCLE_ID = UUID.randomUUID();
    static final StrategyCycle CYCLE = aStrategyCycle()
            .id(STRATEGY_CYCLE_ID)
            .startAmount(new BigDecimal("1000.00"))
            .startDate(TODAY)
            .build();

    static final BigDecimal CURRENT_PRICE = new BigDecimal("50.00");

    static final InfinitePosition POSITION = new InfinitePosition(
            new AccountBalance(0, null, new BigDecimal("20000")), StrategyTicker.SOXL, new BigDecimal("10.00"), 20);

    static final VrPosition VR_POSITION = new VrPosition(
            new AccountBalance(1, new BigDecimal("100.00"), new BigDecimal("5000.00")),
            new BigDecimal("10000.00"), new BigDecimal("15.00"), new BigDecimal("5000.00"), BigDecimal.ZERO);

    // 전략 타입별 상수 — placeOrders 호출 시 캡 분기 결정에 사용
    static final Strategy INFINITE_STRATEGY = aStrategy().accountId(ACCOUNT.userId()).build();
    static final Strategy PRIVACY_STRATEGY = aStrategy()
            .accountId(ACCOUNT.userId())
            .type(StrategyType.PRIVACY)
            .build();
    static final Strategy VR_STRATEGY = aStrategy().accountId(ACCOUNT.userId()).type(StrategyType.VR).build();

    // 실제 capability 구현체로 CycleOrderStrategies 조립 — needsCapCheck() 실제 값 검증
    static final CycleOrderStrategies CYCLE_STRATEGIES = new CycleOrderStrategies(List.of(
            new InfiniteCycleOrderStrategy(null, null),
            new PrivacyCycleOrderStrategy(null),
            new VrCycleOrderStrategy(null),
            new DcaCycleOrderStrategy()));

    static final Instant NOW = Instant.parse("2026-11-27T17:30:00Z"); // 세션 마감 30분 전 — 접수 마감은 20분 뒤

    private TradingOrderExecutor executor() {
        return executor(Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private TradingOrderExecutor executor(Clock clock) {
        // 실제 OrderSubmitter로 선점→접수→기록 경로까지 끝까지 검증
        lenient().when(marketCalendarPort.findSession(any())).thenReturn(Optional.of(
                new MarketSessionTimes(NOW.minusSeconds(3600), NOW.plusSeconds(1800))));
        return new TradingOrderExecutor(orderStore, buyOrderPriceCapper, CYCLE_STRATEGIES, ledgerBudget,
                new AccountBudgetLock(), new OrderSubmitter(orderStore, brokerPort, eventPublisher, new SimpleMeterRegistry()), reconciler,
                eventPublisher, dcaRecorder, marketCalendarPort, clock);
    }

    private Order planned(UUID id, OrderDirection direction, String price, int quantity) {
        return anOrder()
                .id(id)
                .accountId(ACCOUNT.id())
                .strategyCycleId(STRATEGY_CYCLE_ID)
                .tradeDate(TODAY)
                .direction(direction)
                .quantity(BigDecimal.valueOf(quantity))
                .price(new BigDecimal(price))
                .build();
    }

    private OrderResult brokerResult(String externalOrderId) {
        return new OrderResult(externalOrderId);
    }

    // 프로덕션 매핑과 동일한 규칙으로 기대 OrderInstruction 구성 — place() stub 매칭용
    private static OrderInstruction instructionOf(Order order) {
        return new OrderInstruction(order.ticker(), order.direction(), order.orderType(), order.quantity().intValueExact(), order.price(),
                order.id().toString());
    }

    private void givenPlanned(Order... orders) {
        when(orderStore.findPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(List.of(orders));
    }

    private void givenAtOpenPlanned(Order... orders) {
        when(orderStore.findAtOpenPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(List.of(orders));
    }

    @Test
    @DisplayName("BUY 3건 중 2건 잔고 부족이면 InsufficientBalanceEvent가 전략당 정확히 1건(failedCount=2, 일부 접수)")
    void insufficientFundsPublishesOneEventPerCall() {
        Order a = planned(UUID.randomUUID(), OrderDirection.BUY, "50.00", 1);
        Order b = planned(UUID.randomUUID(), OrderDirection.BUY, "49.00", 1);
        Order c = planned(UUID.randomUUID(), OrderDirection.BUY, "48.00", 1);
        givenPlanned(a, b, c);
        when(brokerPort.place(eq(instructionOf(a)), eq(ACCOUNT_REF))).thenReturn(brokerResult("TOSS-1"));
        when(brokerPort.place(eq(instructionOf(b)), eq(ACCOUNT_REF))).thenThrow(StubBrokerApiException.insufficientFunds("부족"));
        when(brokerPort.place(eq(instructionOf(c)), eq(ACCOUNT_REF))).thenThrow(StubBrokerApiException.insufficientFunds("부족"));

        List<Order> result = executor().placeOrders(TODAY, ACCOUNT, CYCLE, null, POSITION, INFINITE_STRATEGY);

        assertThat(result).hasSize(1);
        verify(eventPublisher, times(1)).publishEvent(any(InsufficientBalanceEvent.class));
        verify(eventPublisher).publishEvent(new InsufficientBalanceEvent(ACCOUNT.userId(), ACCOUNT.id(), ACCOUNT.nickname(),
                StrategyTicker.SOXL, StrategyType.INFINITE, 2, true, OrderDirection.BUY));
        verify(eventPublisher, never()).publishEvent(any(TradingErrorEvent.class));
    }

    @Test
    @DisplayName("모든 BUY가 잔고 부족이면 SELL이 접수돼도 partiallyPlaced=false")
    void allBuysFailWithSellPlaced_notPartiallyPlaced() {
        Order buy = planned(UUID.randomUUID(), OrderDirection.BUY, "50.00", 1);
        Order sell = planned(UUID.randomUUID(), OrderDirection.SELL, "60.00", 1);
        givenPlanned(buy, sell);
        when(brokerPort.place(eq(instructionOf(buy)), eq(ACCOUNT_REF))).thenThrow(StubBrokerApiException.insufficientFunds("부족"));
        when(brokerPort.place(eq(instructionOf(sell)), eq(ACCOUNT_REF))).thenReturn(brokerResult("TOSS-S"));

        executor().placeOrders(TODAY, ACCOUNT, CYCLE, null, POSITION, INFINITE_STRATEGY);

        verify(eventPublisher).publishEvent(new InsufficientBalanceEvent(ACCOUNT.userId(), ACCOUNT.id(), ACCOUNT.nickname(),
                StrategyTicker.SOXL, StrategyType.INFINITE, 1, false, OrderDirection.BUY));
    }

    @Test
    @DisplayName("BUY·SELL이 모두 잔고·수량 부족이면 방향별로 이벤트 1건씩, 일부 접수는 같은 방향 기준")
    void mixedDirectionInsufficient_publishesOneEventPerDirection() {
        Order buy = planned(UUID.randomUUID(), OrderDirection.BUY, "50.00", 1);
        Order sell1 = planned(UUID.randomUUID(), OrderDirection.SELL, "60.00", 1);
        Order sell2 = planned(UUID.randomUUID(), OrderDirection.SELL, "61.00", 1);
        givenPlanned(buy, sell1, sell2);
        when(brokerPort.place(eq(instructionOf(buy)), eq(ACCOUNT_REF))).thenThrow(StubBrokerApiException.insufficientFunds("부족"));
        when(brokerPort.place(eq(instructionOf(sell1)), eq(ACCOUNT_REF))).thenThrow(StubBrokerApiException.insufficientFunds("부족"));
        when(brokerPort.place(eq(instructionOf(sell2)), eq(ACCOUNT_REF))).thenReturn(brokerResult("TOSS-S"));

        executor().placeOrders(TODAY, ACCOUNT, CYCLE, null, POSITION, INFINITE_STRATEGY);

        verify(eventPublisher).publishEvent(new InsufficientBalanceEvent(ACCOUNT.userId(), ACCOUNT.id(), ACCOUNT.nickname(),
                StrategyTicker.SOXL, StrategyType.INFINITE, 1, false, OrderDirection.BUY));
        verify(eventPublisher).publishEvent(new InsufficientBalanceEvent(ACCOUNT.userId(), ACCOUNT.id(), ACCOUNT.nickname(),
                StrategyTicker.SOXL, StrategyType.INFINITE, 1, true, OrderDirection.SELL));
        verify(eventPublisher, never()).publishEvent(any(TradingErrorEvent.class));
    }

    @Test
    @DisplayName("잔고 부족 알림 처리 중 예외가 나면 관리자 TradingErrorEvent로 알린다")
    void reportFailure_publishesAdminError() {
        Order b = planned(UUID.randomUUID(), OrderDirection.BUY, "50.00", 1);
        givenPlanned(b);
        when(brokerPort.place(any(OrderInstruction.class), eq(ACCOUNT_REF))).thenThrow(StubBrokerApiException.insufficientFunds("부족"));
        doThrow(new IllegalStateException("boom")).when(eventPublisher).publishEvent(any(InsufficientBalanceEvent.class));

        executor().placeOrders(TODAY, ACCOUNT, CYCLE, null, POSITION, INFINITE_STRATEGY);

        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingErrorEvent t && t.message().contains("잔고 부족 알림 실패")));
    }

    @Test
    @DisplayName("DCA 전략은 InsufficientBalanceEvent 없이 실패 leg마다 INSUFFICIENT_BALANCE 회차 skip을 기록")
    void dcaInsufficientFundsRecordsSkipInsteadOfEvent() {
        Strategy dca = aStrategy().accountId(ACCOUNT.userId()).type(StrategyType.DCA).build();
        Order o = planned(UUID.randomUUID(), OrderDirection.BUY, "50.00", 1).withLeg("DCA_rule-1");
        givenPlanned(o);
        when(brokerPort.place(any(OrderInstruction.class), eq(ACCOUNT_REF))).thenThrow(StubBrokerApiException.insufficientFunds("부족"));

        executor().placeOrders(TODAY, ACCOUNT, CYCLE, null, PlanState.NONE, dca);

        verify(dcaRecorder).recordOrderRejected(eq(dca), eq(ACCOUNT), eq(TODAY), eq("rule-1"), eq(o),
                eq(DcaSkipReason.INSUFFICIENT_BALANCE), any());
        verifyNoInteractions(eventPublisher); // 사용자 알림은 기록과 함께 나간다
    }

    @Test
    @DisplayName("DCA SELL 수량 부족은 INSUFFICIENT_HOLDINGS 회차 skip으로 기록")
    void dcaSellInsufficientRecordsHoldingsSkip() {
        Strategy dca = aStrategy().accountId(ACCOUNT.userId()).type(StrategyType.DCA).build();
        Order o = planned(UUID.randomUUID(), OrderDirection.SELL, "50.00", 1).withLeg("DCA_rule-2");
        givenPlanned(o);
        when(brokerPort.place(any(OrderInstruction.class), eq(ACCOUNT_REF))).thenThrow(StubBrokerApiException.insufficientFunds("부족"));

        executor().placeOrders(TODAY, ACCOUNT, CYCLE, null, PlanState.NONE, dca);

        verify(dcaRecorder).recordOrderRejected(eq(dca), eq(ACCOUNT), eq(TODAY), eq("rule-2"), eq(o),
                eq(DcaSkipReason.INSUFFICIENT_HOLDINGS), eq("증권사 판매 가능 수량 부족"));
    }

    @Test
    @DisplayName("거절된 DCA 주문 하나의 기록이 실패해도 나머지는 기록하고, 기록하지 못한 건수를 사용자에게 한 번 알린다")
    void dcaRejectRecordFailure_isIsolatedAndReportedToUserOnce() {
        Strategy dca = aStrategy().accountId(ACCOUNT.userId()).type(StrategyType.DCA).build();
        List<Order> orders = List.of("DCA_rule-1", "DCA_rule-2", "DCA_rule-3").stream()
                .map(leg -> planned(UUID.randomUUID(), OrderDirection.BUY, "50.00", 1).withLeg(leg)).toList();
        when(orderStore.findPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(orders);
        when(brokerPort.place(any(OrderInstruction.class), eq(ACCOUNT_REF))).thenThrow(StubBrokerApiException.insufficientFunds("부족"));
        for (String failing : List.of("rule-1", "rule-2")) {
            doThrow(new IllegalStateException("이력 저장 실패")).when(dcaRecorder)
                    .recordOrderRejected(any(), any(), any(), eq(failing), any(), any(), any());
        }

        assertThat(executor().placeOrders(TODAY, ACCOUNT, CYCLE, null, PlanState.NONE, dca)).isEmpty();

        verify(dcaRecorder).recordOrderRejected(eq(dca), eq(ACCOUNT), eq(TODAY), eq("rule-3"), eq(orders.get(2)),
                eq(DcaSkipReason.INSUFFICIENT_BALANCE), any());
        for (Order failed : orders.subList(0, 2)) { // 관리자는 실패마다 어느 주문인지 받는다
            verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingErrorEvent t && t.message().contains("orderId=" + failed.id())));
        }
        verify(eventPublisher).publishEvent(new TradingProblemEvent(ACCOUNT.userId(), "증권사 주문 거절",
                "[%s %s 적립식 분할매매] 증권사의 주문 가능 금액이나 판매 가능 수량이 부족해 이번 DCA 주문 2건이 거절됐습니다."
                        .formatted(ACCOUNT.nickname(), dca.ticker())));
    }

    @Test
    @DisplayName("재캡 중 주문 상태 경합(사용자 취소)이면 재캡만 생략하고 남은 PLANNED를 접수")
    void placeOrders_capConflict_skipsCapAndStillPlaces() {
        UUID orderId = UUID.randomUUID();
        Order plannedOrder = planned(orderId, OrderDirection.BUY, "50.00", 10);
        when(buyOrderPriceCapper.capIfNeeded(any(), anyBoolean(), any(), any(), any(), any(), any(), any(), any()))
                .thenThrow(new OrderStateConflictException("경합"));
        givenPlanned(plannedOrder);
        when(brokerPort.place(any(OrderInstruction.class), eq(ACCOUNT_REF))).thenReturn(brokerResult("TOSS-501"));

        List<Order> result = executor().placeOrders(TODAY, ACCOUNT, CYCLE, CURRENT_PRICE, POSITION, INFINITE_STRATEGY);

        assertThat(result).hasSize(1);
        verify(orderStore).markPlaced(orderId, "TOSS-501");
    }

    @Test
    @DisplayName("currentPrice·position 모두 있으면 매수 가격 보정 후 접수")
    void placeOrders_withPriceAndPosition_capsBeforePlacing() {
        UUID orderId = UUID.randomUUID();
        Order plannedOrder = planned(orderId, OrderDirection.BUY, "50.00", 10);
        givenPlanned(plannedOrder);
        when(brokerPort.place(any(OrderInstruction.class), eq(ACCOUNT_REF))).thenReturn(brokerResult("TOSS-001"));

        List<Order> result = executor().placeOrders(TODAY, ACCOUNT, CYCLE, CURRENT_PRICE, POSITION, INFINITE_STRATEGY);

        verify(buyOrderPriceCapper).capIfNeeded(StrategyType.INFINITE, false, TODAY, ACCOUNT,
                STRATEGY_CYCLE_ID, CURRENT_PRICE, POSITION, INFINITE_STRATEGY.ticker(), null);
        assertThat(result).hasSize(1);
        assertThat(result.getFirst().id()).isEqualTo(orderId); // DB PK 보존
        assertThat(result.getFirst().status()).isEqualTo(OrderStatus.PLACED);
        assertThat(result.getFirst().externalOrderId()).isEqualTo("TOSS-001");
        verify(orderStore).markPlaced(orderId, "TOSS-001");
    }

    @Test
    @DisplayName("currentPrice가 없으면 가격 보정 생략 (수동 선행 주문 그대로 접수)")
    void placeOrders_withoutCurrentPrice_skipsCapping() {
        UUID orderId = UUID.randomUUID();
        Order plannedOrder = planned(orderId, OrderDirection.SELL, "60.00", 5);
        givenPlanned(plannedOrder);
        when(brokerPort.place(any(OrderInstruction.class), eq(ACCOUNT_REF))).thenReturn(brokerResult("TOSS-002"));

        executor().placeOrders(TODAY, ACCOUNT, CYCLE, null, POSITION, INFINITE_STRATEGY);

        // currentPrice가 null이면 applyCap이 조기 반환 — capper와 아무 상호작용도 없어야 한다
        verifyNoInteractions(buyOrderPriceCapper);
    }

    @Test
    @DisplayName("PRIVACY + position 없음 → INFINITE 보정 생략 후 PRIVACY 캡 적용")
    void placeOrders_privacyWithoutPosition_appliesPrivacyCap() {
        UUID orderId = UUID.randomUUID();
        Order plannedOrder = planned(orderId, OrderDirection.SELL, "60.00", 5);
        givenPlanned(plannedOrder);
        when(brokerPort.place(any(OrderInstruction.class), eq(ACCOUNT_REF))).thenReturn(brokerResult("TOSS-003"));

        executor().placeOrders(TODAY, ACCOUNT, CYCLE, CURRENT_PRICE, PlanState.NONE, PRIVACY_STRATEGY);

        // PRIVACY 타입으로 위임 — 개별/전체 취소 판단·position/vrPosition 무시는 capIfNeeded 내부(BuyOrderPriceCapperTest)에서 검증
        verify(buyOrderPriceCapper).capIfNeeded(StrategyType.PRIVACY, false, TODAY, ACCOUNT,
                STRATEGY_CYCLE_ID, CURRENT_PRICE, PlanState.NONE, PRIVACY_STRATEGY.ticker(), null);
        verifyNoMoreInteractions(buyOrderPriceCapper);
    }

    @Test
    @DisplayName("VR + vrPosition 없음 → BuyOrderPriceCapper 호출 없이 skip")
    void placeOrders_vrWithoutVrPosition_skipsAllCaps() {
        UUID orderId = UUID.randomUUID();
        Order plannedOrder = planned(orderId, OrderDirection.BUY, "60.00", 1);
        givenPlanned(plannedOrder);
        when(brokerPort.place(any(OrderInstruction.class), eq(ACCOUNT_REF))).thenReturn(brokerResult("TOSS-VR-001"));

        executor().placeOrders(TODAY, ACCOUNT, CYCLE, CURRENT_PRICE, PlanState.NONE, VR_STRATEGY);

        // applyCap의 vrPosition null 가드가 capIfNeeded(@Transactional) 호출 자체를 막는다 — 빈 트랜잭션도 열리지 않음
        verifyNoInteractions(buyOrderPriceCapper);
    }

    @Test
    @DisplayName("INFINITE + position 없음 → BuyOrderPriceCapper 호출 없이 skip")
    void placeOrders_infiniteWithoutPosition_skipsAllCaps() {
        UUID orderId = UUID.randomUUID();
        Order plannedOrder = planned(orderId, OrderDirection.BUY, "60.00", 1);
        givenPlanned(plannedOrder);
        when(brokerPort.place(any(OrderInstruction.class), eq(ACCOUNT_REF))).thenReturn(brokerResult("TOSS-INF-NULL"));

        executor().placeOrders(TODAY, ACCOUNT, CYCLE, CURRENT_PRICE, PlanState.NONE, INFINITE_STRATEGY);

        verifyNoInteractions(buyOrderPriceCapper);
    }

    @Test
    @DisplayName("VR + vrPosition 있음 → 접수 전 VR 매수 사다리 가격 보정(capIfNeeded) 호출")
    void placeOrders_vrWithVrPosition_appliesVrCap() {
        UUID orderId = UUID.randomUUID();
        Order plannedOrder = planned(orderId, OrderDirection.BUY, "60.00", 1);
        givenPlanned(plannedOrder);
        when(brokerPort.place(any(OrderInstruction.class), eq(ACCOUNT_REF))).thenReturn(brokerResult("TOSS-VR-002"));

        executor().placeOrders(TODAY, ACCOUNT, CYCLE, CURRENT_PRICE, VR_POSITION, VR_STRATEGY);

        // VR 타입 + vrPosition non-null → 접수 전 VR 전용 보정 호출
        verify(buyOrderPriceCapper).capIfNeeded(StrategyType.VR, false, TODAY, ACCOUNT,
                STRATEGY_CYCLE_ID, CURRENT_PRICE, VR_POSITION, VR_STRATEGY.ticker(), null);
        verifyNoMoreInteractions(buyOrderPriceCapper);
    }

    @Test
    @DisplayName("계획 주문이 없으면 빈 목록 반환 + Toss 접수 호출 없음")
    void placeOrders_noPlannedOrders_returnsEmpty() {
        givenPlanned();

        List<Order> result = executor().placeOrders(TODAY, ACCOUNT, CYCLE, CURRENT_PRICE, POSITION, INFINITE_STRATEGY);

        assertThat(result).isEmpty();
        verify(brokerPort, never()).place(any(), any());
        verify(orderStore, never()).markPlaced(any(), any());
    }

    // ─── placeAtOpenOrders (Task 4: AT_OPEN 접수도 동일 BUY cap 정책 적용) ──────────

    @Test
    @DisplayName("VR + vrPosition 있음 → AT_OPEN 접수 전 VR 매수 사다리 가격 보정(capIfNeeded, atOpen=true) 호출")
    void placeAtOpenOrders_vrWithVrPosition_appliesVrCapAtOpenScope() {
        UUID orderId = UUID.randomUUID();
        Order plannedOrder = planned(orderId, OrderDirection.BUY, "60.00", 1);
        givenAtOpenPlanned(plannedOrder);
        when(brokerPort.place(any(OrderInstruction.class), eq(ACCOUNT_REF))).thenReturn(brokerResult("TOSS-VR-OPEN-001"));

        List<Order> result = executor().placeAtOpenOrders(TODAY, ACCOUNT, CYCLE, CURRENT_PRICE, VR_POSITION, VR_STRATEGY);

        // AT_OPEN 스코프 전용 보정 — capIfNeeded(atOpen=true)로 위임돼 findAtOpenPlannedByCycleAndDate만 조회한다
        // (atOpen=false 호출은 절대 발생하지 않아야 한다 — 동일 사이클의 AT_CLOSE PLANNED 오염 방지가 이 태스크의 핵심)
        verify(buyOrderPriceCapper).capIfNeeded(StrategyType.VR, true, TODAY, ACCOUNT,
                STRATEGY_CYCLE_ID, CURRENT_PRICE, VR_POSITION, VR_STRATEGY.ticker(), null);
        verifyNoMoreInteractions(buyOrderPriceCapper);
        verify(orderStore, never()).findPlannedByCycleAndDate(any(), any());
        assertThat(result).hasSize(1);
        assertThat(result.getFirst().externalOrderId()).isEqualTo("TOSS-VR-OPEN-001");
    }

    @Test
    @DisplayName("AT_OPEN + currentPrice 없으면 가격 보정 생략")
    void placeAtOpenOrders_withoutCurrentPrice_skipsCapping() {
        UUID orderId = UUID.randomUUID();
        Order plannedOrder = planned(orderId, OrderDirection.SELL, "60.00", 5);
        givenAtOpenPlanned(plannedOrder);
        when(brokerPort.place(any(OrderInstruction.class), eq(ACCOUNT_REF))).thenReturn(brokerResult("TOSS-VR-OPEN-002"));

        executor().placeAtOpenOrders(TODAY, ACCOUNT, CYCLE, null, VR_POSITION, VR_STRATEGY);

        verifyNoInteractions(buyOrderPriceCapper);
    }

    @Test
    @DisplayName("INFINITE + position 있음 → AT_OPEN 스코프 보정(capIfNeeded, atOpen=true) 호출")
    void placeAtOpenOrders_infiniteWithPosition_appliesInfiniteCapAtOpenScope() {
        UUID orderId = UUID.randomUUID();
        Order plannedOrder = planned(orderId, OrderDirection.SELL, "60.00", 5);
        givenAtOpenPlanned(plannedOrder);
        when(brokerPort.place(any(OrderInstruction.class), eq(ACCOUNT_REF))).thenReturn(brokerResult("TOSS-INF-OPEN-001"));

        executor().placeAtOpenOrders(TODAY, ACCOUNT, CYCLE, CURRENT_PRICE, POSITION, INFINITE_STRATEGY);

        verify(buyOrderPriceCapper).capIfNeeded(StrategyType.INFINITE, true, TODAY, ACCOUNT,
                STRATEGY_CYCLE_ID, CURRENT_PRICE, POSITION, INFINITE_STRATEGY.ticker(), null);
        verify(orderStore, never()).findPlannedByCycleAndDate(any(), any());
    }

    @Test
    @DisplayName("PRIVACY → AT_OPEN 스코프 보정(capIfNeeded, atOpen=true) 호출")
    void placeAtOpenOrders_privacy_appliesPrivacyCapAtOpenScope() {
        UUID orderId = UUID.randomUUID();
        Order plannedOrder = planned(orderId, OrderDirection.SELL, "60.00", 5);
        givenAtOpenPlanned(plannedOrder);
        when(brokerPort.place(any(OrderInstruction.class), eq(ACCOUNT_REF))).thenReturn(brokerResult("TOSS-PRIV-OPEN-001"));

        executor().placeAtOpenOrders(TODAY, ACCOUNT, CYCLE, CURRENT_PRICE, PlanState.NONE, PRIVACY_STRATEGY);

        verify(buyOrderPriceCapper).capIfNeeded(StrategyType.PRIVACY, true, TODAY, ACCOUNT,
                STRATEGY_CYCLE_ID, CURRENT_PRICE, PlanState.NONE, PRIVACY_STRATEGY.ticker(), null);
        verify(orderStore, never()).findPlannedByCycleAndDate(any(), any());
    }

    @Test
    @DisplayName("AT_OPEN 계획 주문이 없으면 빈 목록 반환 + Toss 접수 호출 없음")
    void placeAtOpenOrders_noPlannedOrders_returnsEmpty() {
        givenAtOpenPlanned();

        List<Order> result = executor().placeAtOpenOrders(TODAY, ACCOUNT, CYCLE, CURRENT_PRICE, POSITION, INFINITE_STRATEGY);

        assertThat(result).isEmpty();
        verify(brokerPort, never()).place(any(), any());
        verify(orderStore, never()).markPlaced(any(), any());
    }

    @Test
    @DisplayName("복수 계획 주문을 순서대로 접수하고 각각 PLACED 마킹")
    void placeOrders_multiplePlannedOrders_placesAllInOrder() {
        UUID id1 = UUID.randomUUID(), id2 = UUID.randomUUID();
        Order order1 = planned(id1, OrderDirection.BUY, "50.00", 10);
        Order order2 = planned(id2, OrderDirection.SELL, "60.00", 5);
        givenPlanned(order1, order2);
        when(brokerPort.place(eq(instructionOf(order1)), eq(ACCOUNT_REF))).thenReturn(brokerResult("TOSS-101"));
        when(brokerPort.place(eq(instructionOf(order2)), eq(ACCOUNT_REF))).thenReturn(brokerResult("TOSS-102"));

        List<Order> result = executor().placeOrders(TODAY, ACCOUNT, CYCLE, CURRENT_PRICE, POSITION, INFINITE_STRATEGY);

        assertThat(result).hasSize(2);
        assertThat(result.getFirst().id()).isEqualTo(id1);
        assertThat(result.getFirst().externalOrderId()).isEqualTo("TOSS-101");
        assertThat(result.get(1).id()).isEqualTo(id2);
        assertThat(result.get(1).externalOrderId()).isEqualTo("TOSS-102");
        verify(orderStore).markPlaced(id1, "TOSS-101");
        verify(orderStore).markPlaced(id2, "TOSS-102");
    }

    @Test
    @DisplayName("INFINITE 보정 주문은 조회 순서와 무관하게 base 주문 뒤에 접수")
    void placeOrders_correctionOrdersPlacedAfterBase() {
        UUID correctionId = UUID.randomUUID(), baseId = UUID.randomUUID();
        Order correction = anOrder()
                .id(correctionId)
                .accountId(ACCOUNT.id())
                .strategyCycleId(STRATEGY_CYCLE_ID)
                .tradeDate(TODAY)
                .orderLeg("INFINITE_CORRECTION_01")
                .quantity(BigDecimal.ONE)
                .price(new BigDecimal("35.00"))
                .build();
        Order base = anOrder()
                .id(baseId)
                .accountId(ACCOUNT.id())
                .strategyCycleId(STRATEGY_CYCLE_ID)
                .tradeDate(TODAY)
                .orderLeg("INFINITE_EARLY_AVG_BUY")
                .quantity(BigDecimal.valueOf(5))
                .price(new BigDecimal("40.00"))
                .build();
        givenPlanned(correction, base); // 보정이 먼저 조회됨
        when(brokerPort.place(any(OrderInstruction.class), eq(ACCOUNT_REF))).thenReturn(brokerResult("TOSS-1"), brokerResult("TOSS-2"));

        List<Order> result = executor().placeOrders(TODAY, ACCOUNT, CYCLE, CURRENT_PRICE, POSITION, INFINITE_STRATEGY);

        assertThat(result).extracting(Order::id).containsExactly(baseId, correctionId);
        InOrder inOrder = inOrder(brokerPort);
        inOrder.verify(brokerPort).place(eq(instructionOf(base)), eq(ACCOUNT_REF));
        inOrder.verify(brokerPort).place(eq(instructionOf(correction)), eq(ACCOUNT_REF));
    }

    @Test
    @DisplayName("markPlaced 1차 실패 시 1회 재시도 후 성공하면 정상 처리")
    void placeOrders_markPlacedFailsOnce_retriesAndSucceeds() {
        UUID orderId = UUID.randomUUID();
        Order plannedOrder = planned(orderId, OrderDirection.BUY, "50.00", 10);
        givenPlanned(plannedOrder);
        when(brokerPort.place(any(OrderInstruction.class), eq(ACCOUNT_REF))).thenReturn(brokerResult("TOSS-201"));
        doThrow(new RuntimeException("일시적 DB 오류")).doNothing()
                .when(orderStore).markPlaced(orderId, "TOSS-201");

        List<Order> result = executor().placeOrders(TODAY, ACCOUNT, CYCLE, CURRENT_PRICE, POSITION, INFINITE_STRATEGY);

        verify(orderStore, times(2)).markPlaced(orderId, "TOSS-201");
        assertThat(result).hasSize(1); // 재시도 성공 → placed 목록 포함
        verify(eventPublisher, never()).publishEvent(any(TradingErrorEvent.class));
    }

    @Test
    @DisplayName("접수 사이 DB 주문이 취소·삭제됐으면(상태 경합) 재시도 없이 증권사 주문을 즉시 취소")
    void placeOrders_orderCancelledWhilePlacing_cancelsAtBroker() {
        UUID orderId = UUID.randomUUID();
        Order plannedOrder = planned(orderId, OrderDirection.BUY, "50.00", 10);
        givenPlanned(plannedOrder);
        when(brokerPort.place(any(OrderInstruction.class), eq(ACCOUNT_REF))).thenReturn(brokerResult("TOSS-301"));
        doThrow(new OrderStateConflictException("경합")).when(orderStore).markPlaced(orderId, "TOSS-301");
        when(brokerPort.cancel(any(), any())).thenReturn(CancelOutcome.CANCELLED);

        List<Order> result = executor().placeOrders(TODAY, ACCOUNT, CYCLE, CURRENT_PRICE, POSITION, INFINITE_STRATEGY);

        verify(orderStore, times(1)).markPlaced(orderId, "TOSS-301"); // 경합은 재시도로 안 풀린다
        verify(brokerPort).cancel(new CancelInstruction(plannedOrder.ticker(), "TOSS-301"), ACCOUNT_REF);
        assertThat(result).isEmpty();
        verify(eventPublisher, never()).publishEvent(any(TradingErrorEvent.class));
    }

    @Test
    @DisplayName("접수 실패 주문이 그 사이 취소·정리됐어도(FAILED 기록 경합) 남은 주문 접수를 계속한다")
    void placeOrders_markFailedConflict_continuesWithRemainingOrders() {
        UUID failedId = UUID.randomUUID();
        UUID okId = UUID.randomUUID();
        Order failing = planned(failedId, OrderDirection.BUY, "50.00", 10);
        Order ok = planned(okId, OrderDirection.SELL, "60.00", 5);
        givenPlanned(failing, ok);
        when(brokerPort.place(any(OrderInstruction.class), eq(ACCOUNT_REF)))
                .thenThrow(StubBrokerApiException.rejected("증권사 거절"))
                .thenReturn(brokerResult("TOSS-401"));
        doThrow(new OrderStateConflictException("경합")).when(orderStore).markFailed(failedId);

        List<Order> result = executor().placeOrders(TODAY, ACCOUNT, CYCLE, CURRENT_PRICE, POSITION, INFINITE_STRATEGY);

        assertThat(result).extracting(Order::id).containsExactly(okId);
        verify(orderStore).markPlaced(okId, "TOSS-401");
    }

    @Test
    @DisplayName("상태 경합 후 증권사 취소도 실패하면 수동 취소 알림")
    void placeOrders_orderCancelledWhilePlacing_brokerCancelFails_alerts() {
        UUID orderId = UUID.randomUUID();
        Order plannedOrder = planned(orderId, OrderDirection.BUY, "50.00", 10);
        givenPlanned(plannedOrder);
        when(brokerPort.place(any(OrderInstruction.class), eq(ACCOUNT_REF))).thenReturn(brokerResult("TOSS-302"));
        doThrow(new OrderStateConflictException("경합")).when(orderStore).markPlaced(orderId, "TOSS-302");
        doThrow(new RuntimeException("증권사 오류")).when(brokerPort).cancel(any(), any());

        executor().placeOrders(TODAY, ACCOUNT, CYCLE, CURRENT_PRICE, POSITION, INFINITE_STRATEGY);

        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingErrorEvent tee
                && tee.message() != null && tee.message().contains("취소 경합")));
    }

    @Test
    @DisplayName("markPlaced 재시도도 실패하면 DB 불일치 알림 발송")
    void placeOrders_markPlacedFailsTwice_notifiesInconsistency() {
        UUID orderId = UUID.randomUUID();
        Order plannedOrder = planned(orderId, OrderDirection.BUY, "50.00", 10);
        givenPlanned(plannedOrder);
        when(brokerPort.place(any(OrderInstruction.class), eq(ACCOUNT_REF))).thenReturn(brokerResult("TOSS-202"));
        doThrow(new RuntimeException("DB down")).when(orderStore).markPlaced(orderId, "TOSS-202");

        List<Order> result = executor().placeOrders(TODAY, ACCOUNT, CYCLE, CURRENT_PRICE, POSITION, INFINITE_STRATEGY);

        verify(orderStore, times(2)).markPlaced(orderId, "TOSS-202");
        assertThat(result).isEmpty();
        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingErrorEvent tee
                && tee.message() != null && tee.message().contains("DB 불일치")));
    }

    @Test
    @DisplayName("재캡이 BUY 총액을 늘리면 예산을 사이클 원장 잔여(remaining)로 다시 시도한다")
    void recapPassesCycleLedgerRemaining() {
        when(buyOrderPriceCapper.capIfNeeded(StrategyType.INFINITE, false, TODAY, ACCOUNT,
                STRATEGY_CYCLE_ID, CURRENT_PRICE, POSITION, INFINITE_STRATEGY.ticker(), null)).thenReturn(true);
        // 원장 1000 − 같은 날 PLANNED BUY(자기 스코프 50×4=200) = 800. capper가 자기 스코프 원본(200)을 더해 1000으로 맞춘다
        when(ledgerBudget.remaining(CYCLE, TODAY)).thenReturn(new BigDecimal("800.00"));
        givenPlanned();

        executor().placeOrders(TODAY, ACCOUNT, CYCLE, CURRENT_PRICE, POSITION, INFINITE_STRATEGY);

        verify(buyOrderPriceCapper).capIfNeeded(StrategyType.INFINITE, false, TODAY, ACCOUNT,
                STRATEGY_CYCLE_ID, CURRENT_PRICE, POSITION, INFINITE_STRATEGY.ticker(), new BigDecimal("800.00"));
    }

    @Test
    @DisplayName("재캡이 총액을 늘리지 않으면 원장 조회 없음")
    void placeOrders_capWithoutIncrease_noLedgerQuery() {
        givenPlanned();

        executor().placeOrders(TODAY, ACCOUNT, CYCLE, CURRENT_PRICE, PlanState.NONE, PRIVACY_STRATEGY);

        verifyNoInteractions(ledgerBudget);
    }

    @Test
    @DisplayName("접수 전에 잔류 SUBMITTING 대사를 먼저 수행")
    void placeOrders_reconcilesBeforePlacing() {
        givenPlanned();

        executor().placeOrders(TODAY, ACCOUNT, CYCLE, CURRENT_PRICE, POSITION, INFINITE_STRATEGY);

        InOrder inOrder = inOrder(reconciler, orderStore);
        inOrder.verify(reconciler).reconcile(eq(STRATEGY_CYCLE_ID), eq(TODAY), eq(ACCOUNT), any());
        inOrder.verify(orderStore).findPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY);
    }

    @Test
    @DisplayName("개장 접수도 잔류 SUBMITTING 대사를 먼저 수행")
    void placeAtOpenOrders_reconcilesBeforePlacing() {
        givenAtOpenPlanned();

        executor().placeAtOpenOrders(TODAY, ACCOUNT, CYCLE, CURRENT_PRICE, POSITION, INFINITE_STRATEGY);

        InOrder inOrder = inOrder(reconciler, orderStore);
        inOrder.verify(reconciler).reconcile(eq(STRATEGY_CYCLE_ID), eq(TODAY), eq(ACCOUNT), any());
        inOrder.verify(orderStore).findAtOpenPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY);
    }

    @Test
    @DisplayName("루프 도중 취소로 지워진 주문(선점 경합)에는 HTTP를 보내지 않는다")
    void placeEach_orderDeletedMidLoop_notSent() {
        UUID id1 = UUID.randomUUID(), id2 = UUID.randomUUID();
        Order order1 = planned(id1, OrderDirection.BUY, "50.00", 10);
        Order order2 = planned(id2, OrderDirection.SELL, "60.00", 5);
        givenPlanned(order1, order2);
        when(brokerPort.place(eq(instructionOf(order1)), eq(ACCOUNT_REF))).thenReturn(brokerResult("TOSS-601"));
        lenient().doThrow(new OrderStateConflictException("삭제됨")).when(orderStore).markSubmitting(id2);

        List<Order> result = executor().placeOrders(TODAY, ACCOUNT, CYCLE, CURRENT_PRICE, POSITION, INFINITE_STRATEGY);

        assertThat(result).extracting(Order::id).containsExactly(id1);
        verify(brokerPort, times(1)).place(any(OrderInstruction.class), any());
    }

    @Test
    @DisplayName("결과 불명 접수는 FAILED로 쓰지 않고 다음 주문을 계속 접수")
    void placeEach_ambiguousFailure_keepsSubmittingAndContinues() {
        UUID unknownId = UUID.randomUUID(), okId = UUID.randomUUID();
        Order unknown = planned(unknownId, OrderDirection.BUY, "50.00", 10);
        Order ok = planned(okId, OrderDirection.SELL, "60.00", 5);
        givenPlanned(unknown, ok);
        when(brokerPort.place(any(OrderInstruction.class), eq(ACCOUNT_REF)))
                .thenThrow(new StubBrokerApiException("read timed out"))
                .thenReturn(brokerResult("TOSS-701"));

        List<Order> result = executor().placeOrders(TODAY, ACCOUNT, CYCLE, CURRENT_PRICE, POSITION, INFINITE_STRATEGY);

        assertThat(result).extracting(Order::id).containsExactly(okId);
        verify(orderStore, never()).markFailed(unknownId);
        verify(orderStore).markPlaced(okId, "TOSS-701");
    }

    private void verifyUserAlert(String... parts) {
        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingProblemEvent t && ACCOUNT.userId().equals(t.userId())
                && t.message().contains(ACCOUNT.nickname()) && t.message().contains("SOXL")
                && Arrays.stream(parts).allMatch(t.message()::contains)));
    }

    private void verifyNoUserAlert() {
        verify(eventPublisher, never()).publishEvent(argThat((Object ev) -> ev instanceof TradingProblemEvent));
    }

    @Test
    @DisplayName("증권사가 거절한 주문은 전략당 1건으로 묶어 사용자에게 알리고 거절 원문은 싣지 않는다")
    void brokerRejection_alertsUserOnceWithoutRawReason() {
        Order a = planned(UUID.randomUUID(), OrderDirection.BUY, "50.00", 1);
        Order b = planned(UUID.randomUUID(), OrderDirection.BUY, "49.00", 1);
        Order c = planned(UUID.randomUUID(), OrderDirection.SELL, "60.00", 1);
        when(orderStore.findPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(List.of(a, b, c));
        when(brokerPort.place(any(OrderInstruction.class), eq(ACCOUNT_REF)))
                .thenThrow(StubBrokerApiException.rejected("RAW-BODY"))
                .thenThrow(StubBrokerApiException.rejected("RAW-BODY"))
                .thenReturn(brokerResult("TOSS-1"));

        executor().placeOrders(TODAY, ACCOUNT, CYCLE, null, POSITION, INFINITE_STRATEGY);

        verifyUserAlert("2건", "일부 접수");
        verify(eventPublisher, never()).publishEvent(argThat((Object ev) -> ev instanceof TradingProblemEvent t && t.message().contains("RAW-BODY")));
    }

    @Test
    @DisplayName("개장 접수의 거절도 사용자에게 알린다")
    void openRejection_alertsUser() {
        when(orderStore.findAtOpenPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY))
                .thenReturn(List.of(planned(UUID.randomUUID(), OrderDirection.SELL, "60.00", 1)));
        when(brokerPort.place(any(OrderInstruction.class), eq(ACCOUNT_REF))).thenThrow(StubBrokerApiException.rejected("거절"));

        executor().placeAtOpenOrders(TODAY, ACCOUNT, CYCLE, null, POSITION, INFINITE_STRATEGY);

        verifyUserAlert("1건");
    }

    @Test
    @DisplayName("결과 불명 접수는 접수됐을 수 있어 사용자에게 거절로 알리지 않는다")
    void ambiguousFailure_doesNotAlertUser() {
        when(orderStore.findPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY))
                .thenReturn(List.of(planned(UUID.randomUUID(), OrderDirection.BUY, "50.00", 1)));
        when(brokerPort.place(any(OrderInstruction.class), eq(ACCOUNT_REF))).thenThrow(new StubBrokerApiException("read timed out"));

        executor().placeOrders(TODAY, ACCOUNT, CYCLE, null, POSITION, INFINITE_STRATEGY);

        verifyNoUserAlert();
    }

    @Test
    @DisplayName("접수 마감이 지났으면 못 낸 주문 수를 사용자에게 알리고 접수하지 않는다")
    void cutoffPassed_alertsUserWithPendingCount() {
        when(orderStore.findPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(List.of(
                planned(UUID.randomUUID(), OrderDirection.BUY, "50.00", 1), planned(UUID.randomUUID(), OrderDirection.SELL, "60.00", 1)));

        executor(Clock.fixed(NOW.plusSeconds(1200), ZoneOffset.UTC)).placeOrders(TODAY, ACCOUNT, CYCLE, null, POSITION, INFINITE_STRATEGY);

        verifyUserAlert("접수 마감", "2건");
        verify(brokerPort, never()).place(any(), any());
    }

    @Test
    @DisplayName("접수 마감이 지났어도 낼 주문이 없던 전략의 사용자에게는 알리지 않는다")
    void cutoffPassed_noPendingOrders_doesNotAlertUser() {
        executor(Clock.fixed(NOW.plusSeconds(1200), ZoneOffset.UTC)).placeOrders(TODAY, ACCOUNT, CYCLE, null, POSITION, INFINITE_STRATEGY);

        verifyNoUserAlert();
    }

    @Test
    @DisplayName("접수 도중 마감을 넘기면 남은 주문 수를 사용자에게 알린다")
    void cutoffPassedMidLoop_alertsUserWithRemainingCount() {
        when(orderStore.findPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(List.of(
                planned(UUID.randomUUID(), OrderDirection.BUY, "50.00", 1), planned(UUID.randomUUID(), OrderDirection.BUY, "49.00", 1),
                planned(UUID.randomUUID(), OrderDirection.BUY, "48.00", 1)));
        when(brokerPort.place(any(OrderInstruction.class), eq(ACCOUNT_REF))).thenReturn(brokerResult("TOSS-1"));
        Clock clock = mock(Clock.class);
        when(clock.instant()).thenReturn(NOW, NOW, NOW.plusSeconds(1200)); // 진입 확인, 첫 주문, 둘째 주문 직전

        executor(clock).placeOrders(TODAY, ACCOUNT, CYCLE, null, POSITION, INFINITE_STRATEGY);

        verify(brokerPort, times(1)).place(any(), any());
        verifyUserAlert("접수 마감", "2건");
    }

    @Test
    @DisplayName("종료 요청(인터럽트)으로 못 보낸 주문은 거절로 알리지 않는다 — 배치 중단 알림이 따로 나간다")
    void interruptedRejection_doesNotAlertUser() {
        when(orderStore.findPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY))
                .thenReturn(List.of(planned(UUID.randomUUID(), OrderDirection.BUY, "50.00", 1)));
        when(brokerPort.place(any(OrderInstruction.class), eq(ACCOUNT_REF))).thenAnswer(_ -> {
            Thread.currentThread().interrupt();
            throw StubBrokerApiException.rejected("대기 중 인터럽트");
        });

        try {
            executor().placeOrders(TODAY, ACCOUNT, CYCLE, null, POSITION, INFINITE_STRATEGY);
        } finally {
            Thread.interrupted(); // 다음 테스트로 플래그가 새지 않게
        }

        verifyNoUserAlert();
    }

    @Test
    @DisplayName("사용자 알림이 실패해도 접수 결과는 그대로 돌려준다")
    void userAlertFailure_keepsPlacedResult() {
        UUID okId = UUID.randomUUID();
        when(orderStore.findPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(List.of(
                planned(UUID.randomUUID(), OrderDirection.BUY, "50.00", 1), planned(okId, OrderDirection.SELL, "60.00", 1)));
        when(brokerPort.place(any(OrderInstruction.class), eq(ACCOUNT_REF)))
                .thenThrow(StubBrokerApiException.rejected("거절")).thenReturn(brokerResult("TOSS-1"));
        lenient().doThrow(new IllegalStateException("알림 실패")).when(eventPublisher)
                .publishEvent(argThat((Object ev) -> ev instanceof TradingProblemEvent));

        List<Order> placed = executor().placeOrders(TODAY, ACCOUNT, CYCLE, null, POSITION, INFINITE_STRATEGY);

        assertThat(placed).extracting(Order::id).containsExactly(okId);
    }

    @Test
    @DisplayName("마감 배치는 세션 마감 10분 전 직전까지 접수하고, 정각부터는 접수하지 않는다")
    void placeOrders_stopsExactlyTenMinutesBeforeClose() {
        when(orderStore.findPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY))
                .thenReturn(List.of(planned(UUID.randomUUID(), OrderDirection.BUY, "50.00", 1)));
        when(brokerPort.place(any(OrderInstruction.class), eq(ACCOUNT_REF))).thenReturn(brokerResult("TOSS-1"));
        Instant cutoff = NOW.plusSeconds(1200); // 세션 마감(NOW+30분) 10분 전

        List<Order> justBefore = executor(Clock.fixed(cutoff.minusMillis(1), ZoneOffset.UTC))
                .placeOrders(TODAY, ACCOUNT, CYCLE, null, POSITION, INFINITE_STRATEGY);
        List<Order> atCutoff = executor(Clock.fixed(cutoff, ZoneOffset.UTC))
                .placeOrders(TODAY, ACCOUNT, CYCLE, null, POSITION, INFINITE_STRATEGY);

        assertThat(justBefore).hasSize(1);
        assertThat(atCutoff).isEmpty();
        verify(brokerPort, times(1)).place(any(), any());
    }
}
