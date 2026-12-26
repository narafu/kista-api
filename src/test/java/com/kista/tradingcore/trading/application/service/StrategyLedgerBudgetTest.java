package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.model.PlanState;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.tradingcore.matching.domain.model.VrPosition;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import com.kista.tradingcore.matching.domain.strategy.DcaCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.InfiniteCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.PrivacyCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.VrCycleOrderStrategy;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.adapter.out.persistence.TradingBatchRunStore;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static com.kista.tradingcore.support.TradingFixtures.anOrder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class StrategyLedgerBudgetTest {

    static final LocalDate DAY = LocalDate.of(2026, 10, 14);

    CyclePositionStore cyclePositionStore = mock(CyclePositionStore.class);
    OrderStore orderStore = mock(OrderStore.class);
    TradingBatchRunStore batchRunStore = mock(TradingBatchRunStore.class);
    StrategyLedgerBudget budget = new StrategyLedgerBudget(cyclePositionStore, orderStore, batchRunStore, new CycleOrderStrategies(List.of(
            new InfiniteCycleOrderStrategy(null, null), new PrivacyCycleOrderStrategy(null),
            new VrCycleOrderStrategy(null), new DcaCycleOrderStrategy())));

    private static PlannedOrder order(OrderDirection dir, OrderType type, int qty, String price, String leg) {
        return PlannedOrder.of(DAY, StrategyTicker.SOXL, type, dir, qty, new BigDecimal(price), OrderTiming.AT_CLOSE, leg);
    }

    private static PlannedOrder buy(int qty, String price, String leg) {
        return order(OrderDirection.BUY, OrderType.LOC, qty, price, leg);
    }

    private static StrategyCycle cycle(String startAmount) {
        return aStrategyCycle()
                .strategyVersionId(UUID.randomUUID())
                .startAmount(new BigDecimal(startAmount))
                .startDate(DAY)
                .build();
    }

    private static Order saved(StrategyCycle c, OrderDirection dir, OrderStatus status, int qty, String price) {
        return anOrder()
                .strategyCycleId(c.id())
                .tradeDate(DAY)
                .direction(dir)
                .orderLeg("L")
                .quantity(BigDecimal.valueOf(qty))
                .price(new BigDecimal(price))
                .status(status)
                .build();
    }

    @Test
    void buyWithinLedgerKeepsOrders() {
        List<PlannedOrder> orders = List.of(buy(3, "101.44", "PRIVACY_BUY_01"));
        StrategyLedgerBudget.LedgerFit fit = budget.fit(StrategyType.PRIVACY, orders, new BigDecimal("500"));
        assertThat(fit.orders()).isEqualTo(orders);
        assertThat(fit.trimmed()).isFalse();
        assertThat(fit.rejected()).isFalse();
    }

    @Test
    void privacyOverLedgerTrimsBuyQuantityKeepsSells() {
        PlannedOrder sell = order(OrderDirection.SELL, OrderType.LIMIT, 1, "110.00", "PRIVACY_SELL_01");
        StrategyLedgerBudget.LedgerFit fit = budget.fit(StrategyType.PRIVACY,
                List.of(buy(3, "101.44", "PRIVACY_BUY_01"), sell), new BigDecimal("177.61"));
        assertThat(fit.orders()).containsExactly(buy(1, "101.44", "PRIVACY_BUY_01"), sell);
        assertThat(fit.trimmed()).isTrue();
        assertThat(fit.rejected()).isFalse();
    }

    @Test
    void privacyBelowOneShareRejectsAllBuysKeepsSells() {
        PlannedOrder sell = order(OrderDirection.SELL, OrderType.LIMIT, 1, "110.00", "PRIVACY_SELL_01");
        StrategyLedgerBudget.LedgerFit fit = budget.fit(StrategyType.PRIVACY,
                List.of(buy(3, "101.44", "PRIVACY_BUY_01"), sell), new BigDecimal("101.43"));
        assertThat(fit.orders()).containsExactly(sell);
        assertThat(fit.requiredBuyUsd()).isEqualByComparingTo("304.32");
        assertThat(fit.rejected()).isTrue();
    }

    @Test
    void infiniteOverLedgerDropsCorrectionsFirst() {
        PlannedOrder base = buy(10, "20.00", "INFINITE_BUY_01");
        List<PlannedOrder> orders = List.of(base, buy(1, "9.00", "INFINITE_CORRECTION_01"),
                buy(1, "9.00", "INFINITE_CORRECTION_02"), buy(1, "9.00", "INFINITE_CORRECTION_03"));
        StrategyLedgerBudget.LedgerFit fit = budget.fit(StrategyType.INFINITE, orders, new BigDecimal("210"));
        assertThat(fit.orders()).extracting(PlannedOrder::orderLeg)
                .containsExactly("INFINITE_BUY_01", "INFINITE_CORRECTION_01");
        assertThat(fit.trimmed()).isTrue();
        assertThat(fit.rejected()).isFalse();
    }

    // VR 첫 매수(bootstrap)는 원장 예산 안으로 수량을 줄여 낸다 — 매도는 그대로 둔다
    @Test
    void vrBootstrapOverLedgerTrimsQuantity() {
        PlannedOrder sell = order(OrderDirection.SELL, OrderType.LIMIT, 1, "60.00", "VR_SELL_01");
        StrategyLedgerBudget.LedgerFit fit = budget.fit(StrategyType.VR,
                List.of(buy(10, "50.00", "VR_BUY_01"), sell), new BigDecimal("480"));
        assertThat(fit.trimmed()).isTrue();
        assertThat(fit.rejected()).isFalse();
        assertThat(fit.requiredBuyUsd()).isEqualByComparingTo("500.00");
        assertThat(fit.orders()).containsExactly(buy(9, "50.00", "VR_BUY_01"), sell);
    }

    // 1주도 못 사는 예산이면 BUY 전체를 거절한다
    @Test
    void vrBootstrapBelowOneShareRejected() {
        StrategyLedgerBudget.LedgerFit fit = budget.fit(StrategyType.VR,
                List.of(buy(5, "50.00", "VR_BOOTSTRAP_01")), new BigDecimal("40"));
        assertThat(fit.rejected()).isTrue();
        assertThat(fit.orders()).isEmpty();
    }

    @Test
    void dcaAppliesLedger() {
        // DCA도 시드 점유 전략 — 원장 예수금 안이면 통과, 넘으면 BUY 거절
        List<PlannedOrder> orders = List.of(buy(1, "100.00", "DCA_X"));
        assertThat(budget.fit(StrategyType.DCA, orders, new BigDecimal("100.00")).rejected()).isFalse();
        StrategyLedgerBudget.LedgerFit over = budget.fit(StrategyType.DCA, orders, BigDecimal.ZERO);
        assertThat(over.rejected()).isTrue();
        assertThat(over.orders()).isEmpty();
    }

    @Test
    void remainingFallsBackToStartAmountWhenNoPosition() {
        StrategyCycle c = cycle("1000");
        when(cyclePositionStore.findLatestOne(c.id())).thenReturn(Optional.empty());
        when(orderStore.findPlannedOrPlacedByCycleAndDate(c.id(), DAY)).thenReturn(List.of());
        assertThat(budget.remaining(c, DAY)).isEqualByComparingTo("1000");
    }

    @Test
    void remainingSubtractsSameDayCycleBuys() {
        StrategyCycle c = cycle("1000");
        when(cyclePositionStore.findLatestOne(c.id())).thenReturn(Optional.of(
                aCyclePosition()
                        .id(null)
                        .strategyCycleId(c.id())
                        .deposit(new BigDecimal("1000"))
                        .holdings(BigDecimal.ZERO)
                        .build()));
        when(orderStore.findPlannedOrPlacedByCycleAndDate(c.id(), DAY)).thenReturn(List.of(
                saved(c, OrderDirection.BUY, OrderStatus.PLACED, 3, "100"),
                saved(c, OrderDirection.BUY, OrderStatus.SUBMITTING, 1, "100"),
                saved(c, OrderDirection.SELL, OrderStatus.PLACED, 1, "50")));
        assertThat(budget.remaining(c, DAY)).isEqualByComparingTo("600");
    }

    private static Order cancelledBuy(StrategyCycle c, int qty, String price, String ext, String leg, String filledQty, String filledPrice) {
        return anOrder()
                .strategyCycleId(c.id())
                .tradeDate(DAY)
                .orderLeg(leg)
                .quantity(BigDecimal.valueOf(qty))
                .price(new BigDecimal(price))
                .status(OrderStatus.CANCELLED)
                .externalOrderId(ext)
                .filledQuantity(filledQty == null ? null : new BigDecimal(filledQty))
                .filledPrice(filledPrice == null ? null : new BigDecimal(filledPrice))
                .build();
    }

    private BigDecimal remainingWithCancelled(StrategyCycle c, Order... cancelled) {
        when(cyclePositionStore.findLatestOne(c.id())).thenReturn(Optional.of(
                aCyclePosition()
                        .id(null)
                        .strategyCycleId(c.id())
                        .deposit(new BigDecimal("1000"))
                        .holdings(BigDecimal.ZERO)
                        .build()));
        when(orderStore.findPlannedOrPlacedByCycleAndDate(c.id(), DAY)).thenReturn(List.of());
        when(orderStore.findCancelledByCycleAndDate(c.id(), DAY)).thenReturn(List.of(cancelled));
        return budget.remaining(c, DAY);
    }

    @Test
    void remainingSubtractsRecordedFillOfCancelledBuyBeforeReport() {
        StrategyCycle c = cycle("1000");
        when(batchRunStore.isReported(DAY, c.strategyId())).thenReturn(false);
        // 3주 체결 @ 9.50 = 28.50 — 주문 금액 전체(100)가 아니라 체결분만, 미체결(0, price null)은 0
        assertThat(remainingWithCancelled(c,
                cancelledBuy(c, 10, "10.00", "E1", "L", "3", "9.50"),
                cancelledBuy(c, 10, "10.00", "E2", "L", "0", null))).isEqualByComparingTo("971.50");
    }

    @Test
    void remainingChargesFullAmountWhenCancelledFillUnknown() {
        StrategyCycle c = cycle("1000");
        when(batchRunStore.isReported(DAY, c.strategyId())).thenReturn(false);
        assertThat(remainingWithCancelled(c, cancelledBuy(c, 10, "10.00", "E1", "L", null, null))).isEqualByComparingTo("900");
    }

    @Test
    void remainingIgnoresCancelledAfterReport() {
        StrategyCycle c = cycle("1000");
        when(batchRunStore.isReported(DAY, c.strategyId())).thenReturn(true);
        assertThat(remainingWithCancelled(c, cancelledBuy(c, 10, "10.00", "E1", "L", "3", "9.50"))).isEqualByComparingTo("1000");
        verify(orderStore, never()).findCancelledByCycleAndDate(c.id(), DAY);
    }

    @Test
    void remainingIgnoresSellUnplacedAndUnknownLegCancelled() {
        StrategyCycle c = cycle("1000");
        when(batchRunStore.isReported(DAY, c.strategyId())).thenReturn(false);
        Order sell = saved(c, OrderDirection.SELL, OrderStatus.CANCELLED, 10, "10.00");
        assertThat(remainingWithCancelled(c, sell,
                cancelledBuy(c, 10, "10.00", null, "L", null, null),                       // 접수 전 취소
                cancelledBuy(c, 10, "10.00", "E1", Order.UNKNOWN_LEG, null, null)))        // 수동 보정 행
                .isEqualByComparingTo("1000");
    }

    @Test
    void repricedReorderWithZeroFillOriginalDoesNotDoubleCharge() {
        StrategyCycle c = cycle("1000");
        when(batchRunStore.isReported(DAY, c.strategyId())).thenReturn(false);
        when(cyclePositionStore.findLatestOne(c.id())).thenReturn(Optional.of(
                aCyclePosition()
                        .id(null)
                        .strategyCycleId(c.id())
                        .deposit(new BigDecimal("1000"))
                        .holdings(BigDecimal.ZERO)
                        .build()));
        // 원본(0 체결, 취소) + 가격만 바꾼 재주문(PLACED 100) → 약정 100만 잡힌다
        when(orderStore.findPlannedOrPlacedByCycleAndDate(c.id(), DAY)).thenReturn(List.of(saved(c, OrderDirection.BUY, OrderStatus.PLACED, 10, "10")));
        when(orderStore.findCancelledByCycleAndDate(c.id(), DAY)).thenReturn(List.of(cancelledBuy(c, 10, "10.00", "E1", "L", "0", null)));
        assertThat(budget.remaining(c, DAY)).isEqualByComparingTo("900");
    }

    // 체결량을 모르는 취소 매수는 poolUsed에 없으므로 사이클 매수 한도(750 − 사용 100)에서도 주문 금액 전체를 뺀다
    private BigDecimal remainingWithCancelled(StrategyType type, PlanState state, String ledger, String cancelledFilledQuantity, Order... open) {
        StrategyCycle c = cycle("2000");
        when(cyclePositionStore.findLatestOne(c.id())).thenReturn(Optional.of(
                aCyclePosition().id(null).strategyCycleId(c.id()).deposit(new BigDecimal(ledger)).holdings(BigDecimal.ZERO).build()));
        when(orderStore.findPlannedOrPlacedByCycleAndDate(c.id(), DAY)).thenReturn(List.of(open));
        when(orderStore.findCancelledByCycleAndDate(c.id(), DAY)).thenReturn(List.of(anOrder().strategyCycleId(c.id()).tradeDate(DAY)
                .direction(OrderDirection.BUY).quantity(BigDecimal.valueOf(5)).price(new BigDecimal("100")).status(OrderStatus.CANCELLED)
                .externalOrderId("E1").orderLeg("VR_BUY_01").filledPrice(new BigDecimal("100"))
                .filledQuantity(cancelledFilledQuantity == null ? null : new BigDecimal(cancelledFilledQuantity)).build()));
        return budget.remainingWithinCycleLimit(c, DAY, type, state);
    }

    private static final VrPosition VR_POSITION = new VrPosition(new AccountBalance(0, null, new BigDecimal("2000.00")),
            BigDecimal.ZERO, new BigDecimal("15.00"), new BigDecimal("750.00"), new BigDecimal("100.00"));

    @Test
    void unknownCancelledFillIsSubtractedFromVrCycleLimit() {
        // 원장 2000 − 500 = 1500이지만 사이클 한도는 650 − 500 = 150
        assertThat(remainingWithCancelled(StrategyType.VR, VR_POSITION, "2000", null)).isEqualByComparingTo("150");
        // 같은 날 열린 매수 60도 한도에서 뺀다
        assertThat(remainingWithCancelled(StrategyType.VR, VR_POSITION, "2000", null,
                saved(cycle("1"), OrderDirection.BUY, OrderStatus.PLACED, 2, "30"))).isEqualByComparingTo("90");
        // 원장이 더 작으면 원장을 쓴다
        assertThat(remainingWithCancelled(StrategyType.VR, VR_POSITION, "600", null)).isEqualByComparingTo("100");
    }

    @Test
    void exhaustedCycleLimitIsZeroNotNegative() {
        // 한도보다 많이 빠져도 음수가 아니다 — 음수면 SELL만 있는 계획까지 BUY 거절로 잡힌다
        assertThat(remainingWithCancelled(StrategyType.VR, VR_POSITION, "2000", null,
                saved(cycle("1"), OrderDirection.BUY, OrderStatus.PLACED, 20, "30"))).isEqualByComparingTo("0");
    }

    @Test
    void knownCancelledFillOrOtherStrategyKeepsLedgerRemaining() {
        // 체결량을 알면 poolUsed에 이미 들어 있어 원장에서만 뺀다
        assertThat(remainingWithCancelled(StrategyType.VR, VR_POSITION, "2000", "1")).isEqualByComparingTo("1900");
        assertThat(remainingWithCancelled(StrategyType.INFINITE, PlanState.NONE, "2000", null)).isEqualByComparingTo("1500");
    }
}
