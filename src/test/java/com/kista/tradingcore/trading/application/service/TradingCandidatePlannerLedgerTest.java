package com.kista.tradingcore.trading.application.service;

import static org.mockito.Mockito.inOrder;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import com.kista.tradingcore.trading.application.event.TradingProblemEvent;
import org.springframework.transaction.support.TransactionOperations;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.tradingcore.matching.domain.model.VrPosition;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import com.kista.tradingcore.matching.domain.strategy.InfiniteCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.VrCycleOrderStrategy;
import com.kista.tradingcore.support.TradingFixtures;
import com.kista.tradingcore.trading.application.event.InsufficientBalanceEvent;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.adapter.out.persistence.TradingBatchRunStore;
import com.kista.tradingcore.trading.application.service.support.TradingBatchGuard;
import com.kista.tradingcore.trading.application.service.support.TradingOrderPlanner;
import com.kista.tradingcore.trading.application.service.support.TradingParallelRunner;
import com.kista.tradingcore.trading.domain.model.BatchContext;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.Mockito.times;
import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static com.kista.tradingcore.support.TradingFixtures.anOrder;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// 같은 날 재실행 시 이미 저장된 슬롯은 원장 잔여에서 한 번만 차감된다(신규 후보가 같은 슬롯을 다시 세지 않는다)
class TradingCandidatePlannerLedgerTest {

    static final LocalDate DAY = LocalDate.of(2026, 10, 14);

    @Test
    void alreadySavedSlotIsSubtractedOnceNotTwice() throws Exception {
        OrderStore orderStore = mock(OrderStore.class);
        CyclePositionStore cyclePositionStore = mock(CyclePositionStore.class);
        TradingOrderPlanner orderPlanner = mock(TradingOrderPlanner.class);
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        CycleOrderStrategies strategies = new CycleOrderStrategies(List.of(new InfiniteCycleOrderStrategy(null, null)));
        StrategyCycleStore strategyCycleStore = mock(StrategyCycleStore.class);
        TradingCandidatePlanner planner = new TradingCandidatePlanner(orderStore, null, orderPlanner, null, strategies,
                new StrategyLedgerBudget(cyclePositionStore, orderStore, mock(TradingBatchRunStore.class), strategies), null, publisher,
                new TradingBatchGuard(publisher), new AccountBudgetLock(), null, null, new TradingParallelRunner(0), strategyCycleStore,
                activeStrategies(), TransactionOperations.withoutTransaction());

        TradingAccount account = TradingFixtures.tradingAccount(UUID.randomUUID(), UUID.randomUUID());
        Strategy strategy = aStrategy().accountId(account.id()).build();
        StrategyCycle cycle = aStrategyCycle()
                .strategyId(strategy.id())
                .strategyVersionId(UUID.randomUUID())
                .startAmount(new BigDecimal("100"))
                .startDate(DAY.minusDays(1))
                .build();
        BatchContext ctx = new BatchContext(strategy, cycle, account, TradingFixtures.tradingUserProfile(account.userId()));
        when(strategyCycleStore.requireLatestByStrategyId(strategy.id())).thenReturn(cycle);

        // 원장 100: 슬롯 A(60)는 이미 저장됨, 신규 후보는 A(중복)+B(30) — A를 다시 세면 40 < 90으로 B까지 거절된다
        PlannedOrder slotA = PlannedOrder.of(DAY, StrategyTicker.SOXL, OrderType.LOC, OrderDirection.BUY, 3,
                new BigDecimal("20"), OrderTiming.AT_CLOSE, "INFINITE_BUY_01");
        PlannedOrder slotB = PlannedOrder.of(DAY, StrategyTicker.SOXL, OrderType.LOC, OrderDirection.BUY, 1,
                new BigDecimal("30"), OrderTiming.AT_CLOSE, "INFINITE_BUY_02");
        Order savedA = anOrder()
                .accountId(account.id())
                .strategyCycleId(cycle.id())
                .tradeDate(DAY)
                .orderLeg("INFINITE_BUY_01")
                .quantity(BigDecimal.valueOf(3))
                .price(new BigDecimal("20"))
                .build();
        when(cyclePositionStore.findLatestOne(cycle.id())).thenReturn(Optional.of(
                aCyclePosition()
                        .id(null)
                        .strategyCycleId(cycle.id())
                        .deposit(new BigDecimal("100"))
                        .holdings(BigDecimal.ZERO)
                        .build()));
        when(orderStore.findPlannedOrPlacedByCycleAndDate(cycle.id(), DAY)).thenReturn(List.of(savedA));

        planner.saveAllocatedOrders(List.of(new TradingCandidatePlanner.CyclePlanCandidate(
                new TradingCandidatePlanner.CycleState(ctx, new AccountBalance(0, null, new BigDecimal("100")), null, null, null), List.of(slotA, slotB), true)), DAY);

        verify(orderPlanner).savePlannedOrders(List.of(slotB), account, cycle.id());
        verify(publisher, never()).publishEvent(any(InsufficientBalanceEvent.class));
    }

    // INFINITE: 계획 때 보유 10주, 이미 예약된 SELL 6주, 신규 SELL 5주(합계 11 > 10) + BUY 1건을 저장 단계에 넘긴다
    private void saveSellAndBuy(BigDecimal latestHoldings, List<PlannedOrder> expectedSaved, int expectedAlerts) throws Exception {
        saveSellAndBuy(latestHoldings, expectedSaved, expectedAlerts, null, 6, List.of());
    }

    // cycleEnd: 저장 직전 다시 읽은 사이클의 종료일(진행 중이면 null), reservedSell: 이미 예약된 SELL 수량, cancelledSells: 같은 날 접수 뒤 취소된 SELL
    private void saveSellAndBuy(BigDecimal latestHoldings, List<PlannedOrder> expectedSaved, int expectedAlerts, LocalDate cycleEnd,
                                int reservedSell, List<Order> cancelledSells) throws Exception {
        StrategyCycleStore strategyCycleStore = mock(StrategyCycleStore.class);
        OrderStore orderStore = mock(OrderStore.class);
        CyclePositionStore cyclePositionStore = mock(CyclePositionStore.class);
        TradingOrderPlanner orderPlanner = mock(TradingOrderPlanner.class);
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        CycleOrderStrategies strategies = new CycleOrderStrategies(List.of(new InfiniteCycleOrderStrategy(null, null)));
        TradingCandidatePlanner planner = new TradingCandidatePlanner(orderStore, null, orderPlanner, null, strategies,
                new StrategyLedgerBudget(cyclePositionStore, orderStore, mock(TradingBatchRunStore.class), strategies), null, publisher,
                new TradingBatchGuard(publisher), new AccountBudgetLock(), null, null, new TradingParallelRunner(0), strategyCycleStore,
                activeStrategies(), TransactionOperations.withoutTransaction());
        TradingAccount account = TradingFixtures.tradingAccount(UUID.randomUUID(), UUID.randomUUID());
        Strategy strategy = aStrategy().accountId(account.id()).build();
        StrategyCycle cycle = aStrategyCycle().strategyId(strategy.id()).strategyVersionId(UUID.randomUUID())
                .startAmount(new BigDecimal("100")).startDate(DAY.minusDays(1)).build();
        BatchContext ctx = new BatchContext(strategy, cycle, account, TradingFixtures.tradingUserProfile(account.userId()));
        when(strategyCycleStore.requireLatestByStrategyId(strategy.id())).thenReturn(cycleEnd == null ? cycle
                : aStrategyCycle().id(cycle.id()).strategyId(strategy.id()).startAmount(cycle.startAmount()).startDate(cycle.startDate()).endDate(cycleEnd).build());
        Order reserved = anOrder().accountId(account.id()).strategyCycleId(cycle.id()).tradeDate(DAY)
                .direction(OrderDirection.SELL).orderLeg("RESERVED").quantity(BigDecimal.valueOf(reservedSell)).price(new BigDecimal("30")).build();
        when(cyclePositionStore.findLatestOne(cycle.id())).thenReturn(Optional.of(aCyclePosition().id(null).strategyCycleId(cycle.id())
                .deposit(new BigDecimal("100")).holdings(latestHoldings).build()));
        when(orderStore.findPlannedOrPlacedByCycleAndDate(cycle.id(), DAY)).thenReturn(List.of(reserved));
        when(orderStore.findCancelledByCycleAndDate(cycle.id(), DAY)).thenReturn(cancelledSells);

        planner.saveAllocatedOrders(List.of(new TradingCandidatePlanner.CyclePlanCandidate(
                new TradingCandidatePlanner.CycleState(ctx, new AccountBalance(10, new BigDecimal("20"), new BigDecimal("100")), null, null, null),
                List.of(SELL, BUY), true)), DAY);

        if (cycleEnd != null) {
            verify(orderPlanner, never()).savePlannedOrders(any(), any(), any());
            return;
        }
        // 투자금 변경과 같은 사이클 행을 잠근 뒤 원장을 다시 읽고 저장한다
        var order = inOrder(strategyCycleStore, cyclePositionStore, orderPlanner);
        order.verify(strategyCycleStore).lockForUpdate(cycle.id());
        order.verify(cyclePositionStore, times(2)).findLatestOne(cycle.id());
        order.verify(orderPlanner).savePlannedOrders(expectedSaved, account, cycle.id());
        verify(publisher, times(expectedAlerts)).publishEvent(any(TradingProblemEvent.class));
        verify(publisher, never()).publishEvent(any(TradingErrorEvent.class));
    }

    private static final PlannedOrder SELL = PlannedOrder.of(DAY, StrategyTicker.SOXL, OrderType.LIMIT, OrderDirection.SELL, 5,
            new BigDecimal("40"), OrderTiming.AT_CLOSE, "SELL_LEG");
    private static final PlannedOrder BUY = PlannedOrder.of(DAY, StrategyTicker.SOXL, OrderType.LOC, OrderDirection.BUY, 1,
            new BigDecimal("30"), OrderTiming.AT_CLOSE, "BUY_LEG");

    @Test
    void sellIsDroppedWhenReservedSumExceedsHoldingsWithdrawnBeforePlanning() throws Exception {
        // 개장 매도 접수 뒤 인출하면 마감 계획도 줄어든 보유(10주)를 쓴다 — 계획 뒤 보유가 그대로여도 예약 6 + 신규 5 = 11 > 10
        saveSellAndBuy(BigDecimal.TEN, List.of(BUY), 1);
    }

    @Test
    void sellIsKeptWhenReservedSumEqualsHoldings() throws Exception {
        saveSellAndBuy(BigDecimal.TEN, List.of(SELL, BUY), 0, null, 5, List.of()); // 5 + 5 = 10 — 평소의 3/4 + 1/4
    }

    @Test
    void onlySellIsDroppedWithUserAlertWhenHoldingsReduced() throws Exception {
        saveSellAndBuy(new BigDecimal("9"), List.of(BUY), 1); // 9 − 예약 6 = 3 < 5
    }

    // 접수된 SELL 5주가 취소된 뒤 같은 날 다시 계획했다 — 체결분은 리포트 전이라 원장 보유(10주)에 아직 남아 있다
    private static Order cancelledSell(String filledQuantity) {
        return anOrder().tradeDate(DAY).direction(OrderDirection.SELL).orderLeg("SELL_LEG").quantity(BigDecimal.valueOf(5))
                .price(new BigDecimal("40")).status(OrderStatus.CANCELLED).externalOrderId("E1")
                .filledQuantity(filledQuantity == null ? null : new BigDecimal(filledQuantity)).build();
    }

    @Test
    void sellIsDroppedWhenCancelledSellWasPartiallyFilled() throws Exception {
        saveSellAndBuy(BigDecimal.TEN, List.of(BUY), 1, null, 4, List.of(cancelledSell("2"))); // 10 − 예약 4 − 체결 2 = 4 < 5
    }

    @Test
    void sellIsKeptWhenItFitsAfterPartialFillOfCancelledSell() throws Exception {
        saveSellAndBuy(BigDecimal.TEN, List.of(SELL, BUY), 0, null, 4, List.of(cancelledSell("1"))); // 10 − 4 − 1 = 5
    }

    @Test
    void sellIsKeptWhenCancelledSellHadNoFill() throws Exception {
        saveSellAndBuy(BigDecimal.TEN, List.of(SELL, BUY), 0, null, 5, List.of(cancelledSell("0"))); // 체결이 없으면 가용 수량이 줄지 않는다
    }

    @Test
    void sellIsDroppedWhenCancelledSellFillIsUnknown() throws Exception {
        saveSellAndBuy(BigDecimal.TEN, List.of(BUY), 1, null, 4, List.of(cancelledSell(null))); // 체결량을 모르면 주문 수량 5주가 다 체결된 것으로 본다
    }

    // 배치 시작 뒤 수동 보정으로 청산돼 사이클이 끝났으면 BUY도 저장하지 않는다 — 끝난 사이클의 체결은 리포트되지 않는다
    @Test
    void nothingIsSavedWhenCycleEndedWhilePlanning() throws Exception {
        saveSellAndBuy(BigDecimal.ZERO, List.of(), 0, DAY, 6, List.of());
    }

    // 첫 개장 직전에 잠근 시작 전 VR 재설정이 사이클 버전을 바꿨으면 옛 설정으로 계산한 주문을 저장하지 않는다
    @Test
    void nothingIsSavedWhenCycleVersionChangedWhilePlanning() throws Exception {
        OrderStore orderStore = mock(OrderStore.class);
        TradingOrderPlanner orderPlanner = mock(TradingOrderPlanner.class);
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        StrategyCycleStore strategyCycleStore = mock(StrategyCycleStore.class);
        TradingCandidatePlanner planner = new TradingCandidatePlanner(orderStore, null, orderPlanner, null, null, null, null, publisher,
                new TradingBatchGuard(publisher), new AccountBudgetLock(), null, null, new TradingParallelRunner(0), strategyCycleStore,
                activeStrategies(), TransactionOperations.withoutTransaction());
        TradingAccount account = TradingFixtures.tradingAccount(UUID.randomUUID(), UUID.randomUUID());
        Strategy strategy = aStrategy().accountId(account.id()).build();
        StrategyCycle planned = aStrategyCycle().strategyId(strategy.id()).strategyVersionId(UUID.randomUUID()).build();
        BatchContext ctx = new BatchContext(strategy, planned, account, TradingFixtures.tradingUserProfile(account.userId()));
        when(strategyCycleStore.requireLatestByStrategyId(strategy.id()))
                .thenReturn(aStrategyCycle().id(planned.id()).strategyId(strategy.id()).strategyVersionId(UUID.randomUUID()).build());

        planner.saveAllocatedOrders(List.of(new TradingCandidatePlanner.CyclePlanCandidate(
                new TradingCandidatePlanner.CycleState(ctx, new AccountBalance(0, null, new BigDecimal("100")), null, null, null), List.of(BUY), false)), DAY);

        verify(orderPlanner, never()).savePlannedOrders(any(), any(), any());
        verify(publisher).publishEvent(any(TradingProblemEvent.class)); // 사용자에게 알린다
    }

    // VR 한도 750에서 체결량을 모르는 취소 매수(cancelledAmount)가 있을 때 신규 bootstrap 7주 @10 저장 — 원장은 2000이라 넉넉하다
    private void saveVrBootstrap(String cancelledAmount, int expectedQuantity) throws Exception {
        OrderStore orderStore = mock(OrderStore.class);
        CyclePositionStore cyclePositionStore = mock(CyclePositionStore.class);
        TradingOrderPlanner orderPlanner = mock(TradingOrderPlanner.class);
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        StrategyCycleStore strategyCycleStore = mock(StrategyCycleStore.class);
        CycleOrderStrategies strategies = new CycleOrderStrategies(List.of(new VrCycleOrderStrategy(null)));
        TradingCandidatePlanner planner = new TradingCandidatePlanner(orderStore, null, orderPlanner, null, strategies,
                new StrategyLedgerBudget(cyclePositionStore, orderStore, mock(TradingBatchRunStore.class), strategies), null, publisher,
                new TradingBatchGuard(publisher), new AccountBudgetLock(), null, null, new TradingParallelRunner(0), strategyCycleStore,
                activeStrategies(), TransactionOperations.withoutTransaction());
        TradingAccount account = TradingFixtures.tradingAccount(UUID.randomUUID(), UUID.randomUUID());
        Strategy strategy = aStrategy().accountId(account.id()).type(StrategyType.VR).ticker(StrategyTicker.TQQQ).build();
        StrategyCycle cycle = aStrategyCycle().strategyId(strategy.id()).startDate(DAY.minusDays(1)).build();
        BatchContext ctx = new BatchContext(strategy, cycle, account, TradingFixtures.tradingUserProfile(account.userId()));
        when(strategyCycleStore.requireLatestByStrategyId(strategy.id())).thenReturn(cycle);
        when(cyclePositionStore.findLatestOne(cycle.id())).thenReturn(Optional.of(aCyclePosition().id(null).strategyCycleId(cycle.id())
                .deposit(new BigDecimal("2000")).holdings(BigDecimal.ZERO).build()));
        when(orderStore.findCancelledByCycleAndDate(cycle.id(), DAY)).thenReturn(List.of(anOrder().tradeDate(DAY)
                .direction(OrderDirection.BUY).orderLeg("VR_BUY_01").quantity(BigDecimal.ONE).price(new BigDecimal(cancelledAmount))
                .status(OrderStatus.CANCELLED).externalOrderId("E1").filledQuantity(null).build()));
        AccountBalance balance = new AccountBalance(0, null, new BigDecimal("2000"));
        VrPosition position = new VrPosition(balance, BigDecimal.ZERO, new BigDecimal("15"), new BigDecimal("750"), BigDecimal.ZERO);
        PlannedOrder bootstrap = PlannedOrder.of(DAY, StrategyTicker.TQQQ, OrderType.LOC, OrderDirection.BUY, 7,
                new BigDecimal("10"), OrderTiming.AT_CLOSE, "VR_BUY_01");

        planner.saveAllocatedOrders(List.of(new TradingCandidatePlanner.CyclePlanCandidate(
                new TradingCandidatePlanner.CycleState(ctx, balance, position, null, null), List.of(bootstrap), false)), DAY);

        if (expectedQuantity > 0) {
            verify(orderPlanner).savePlannedOrders(List.of(bootstrap.withQuantity(expectedQuantity)), account, cycle.id());
        } else {
            verify(orderPlanner, never()).savePlannedOrders(any(), any(), any());
        }
        verify(publisher, times(expectedQuantity > 0 ? 0 : 1)).publishEvent(any(InsufficientBalanceEvent.class));
    }

    @Test
    void vrBuyIsTrimmedToCycleLimitWhenCancelledFillIsUnknown() throws Exception {
        saveVrBootstrap("700", 5); // 한도 750 − 700 = 50 → 5주
    }

    @Test
    void vrBuyIsRejectedWhenUnknownCancelledFillUsesUpCycleLimit() throws Exception {
        saveVrBootstrap("750", 0);
    }

    // 저장 직전 재확인에서 전략이 여전히 ACTIVE인 저장소
    private static StrategyStore activeStrategies() {
        StrategyStore strategyStore = mock(StrategyStore.class);
        when(strategyStore.lockIfActive(any())).thenReturn(true);
        return strategyStore;
    }
}
