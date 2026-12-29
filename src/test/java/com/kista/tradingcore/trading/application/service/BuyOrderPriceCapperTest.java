package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.matching.domain.model.PlanState;
import com.kista.tradingcore.matching.domain.strategy.InfiniteInput;
import com.kista.tradingcore.matching.domain.strategy.PlanCommon;
import com.kista.tradingcore.trading.application.service.support.TradingOrderPlanner;

import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.model.InfinitePosition;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.matching.domain.strategy.VrCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.VrStrategy;
import com.kista.tradingcore.matching.domain.model.VrPosition;
import com.kista.tradingcore.trading.application.port.output.OrderPort;
import com.kista.tradingcore.trading.application.port.output.StrategyCyclePort;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.InfiniteCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.InfiniteStrategy;
import com.kista.tradingcore.matching.domain.strategy.ReverseInfiniteStrategy;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.*;
import com.kista.shared.kernel.StrategyType;
import static com.kista.tradingcore.support.TradingFixtures.anAccount;
import static com.kista.tradingcore.support.TradingFixtures.anOrder;

// BUY PLANNED 가격이 currentPrice × 1.05 초과 시 전략별 재산정 위임 후 영속화 — I/O 오케스트레이션만 검증
// 캡 가격 재산정 공식(병합/보정 등)은 InfiniteStrategyTypeTest.buildCappedBuyOrders / VrStrategyTypeTest.buildCappedBuyOrders 참고
// CycleOrderStrategy 자체를 mock해 capBuyOrders만 stub한다(개별 캡 여부는 StrategyType.capability() 상수) — 실제 계산 로직 검증은 이 파일의 책임이 아니다
@ExtendWith(MockitoExtension.class)
class BuyOrderPriceCapperTest {

    @Mock OrderPort orderPort;
    @Mock TradingOrderPlanner orderPlanner;
    @Mock StrategyCyclePort strategyCyclePort;
    @Mock CycleOrderStrategy infiniteType;
    @Mock CycleOrderStrategy privacyType;
    @Mock CycleOrderStrategy vrType;
    @Captor ArgumentCaptor<List<PlannedOrder>> ordersCaptor;

    static final LocalDate TODAY = LocalDate.now();

    static final TradingAccount ACCOUNT = TradingAccount.from(anAccount().build());

    static final UUID STRATEGY_CYCLE_ID = UUID.randomUUID();

    static final InfinitePosition POSITION = new InfinitePosition(
            new AccountBalance(0, null, new BigDecimal("20000")), StrategyTicker.SOXL, new BigDecimal("10.00"), 20);

    static final VrPosition VR_POSITION = new VrPosition(
            new AccountBalance(1, new BigDecimal("100.00"), new BigDecimal("5000.00")),
            new BigDecimal("10000.00"), new BigDecimal("15.00"), new BigDecimal("5000.00"), BigDecimal.ZERO, 0);

    BuyOrderPriceCapper capper;

    @BeforeEach
    void setUp() {
        lenient().when(infiniteType.cycleType()).thenReturn(StrategyType.INFINITE);
        lenient().when(privacyType.cycleType()).thenReturn(StrategyType.PRIVACY);
        lenient().when(vrType.cycleType()).thenReturn(StrategyType.VR);
        // 이미 접수된 몫 제외는 기본 구현(그대로) — 전략별 규칙은 TradingOrderSlotsTest가 실제 커널로 검증한다
        lenient().when(infiniteType.excludeCoveredBuys(any(), any(), any(), any())).thenCallRealMethod();
        CycleOrderStrategies cycleOrderStrategies = new CycleOrderStrategies(List.of(infiniteType, privacyType, vrType));
        capper = new BuyOrderPriceCapper(orderPort, orderPlanner, cycleOrderStrategies, strategyCyclePort);
    }

    private Order buy(String price, int quantity) {
        return anOrder()
                .id(null)
                .accountId(null)
                .strategyCycleId(null)
                .tradeDate(TODAY)
                .quantity(BigDecimal.valueOf(quantity))
                .price(new BigDecimal(price))
                .build();
    }

    private Order leg(String orderLeg, OrderStatus status) {
        return anOrder()
                .accountId(null)
                .strategyCycleId(STRATEGY_CYCLE_ID)
                .tradeDate(TODAY)
                .orderLeg(orderLeg)
                .quantity(BigDecimal.valueOf(9))
                .price(new BigDecimal("60.00"))
                .status(status)
                .build();
    }

    private Order sell(String price, int quantity) {
        return anOrder()
                .id(null)
                .accountId(null)
                .strategyCycleId(null)
                .tradeDate(TODAY)
                .direction(OrderDirection.SELL)
                .quantity(BigDecimal.valueOf(quantity))
                .price(new BigDecimal(price))
                .build();
    }

    // ─── prepareForAllocation ─────────────────────────────────────────────

    @Test
    void prepareForAllocation_infiniteCap_returnsCappedBuysAndCorrectionsWithoutPersistence() {
        PlannedOrder originalBuy = buy("60.00", 1).toPlanned();
        PlannedOrder cappedBuy = buy("52.50", 9).toPlanned();
        PlannedOrder correction = buy("50.00", 1).toPlanned();
        when(infiniteType.capBuyOrders(eq(List.of(originalBuy)), eq(new BigDecimal("52.50")),
                eq(POSITION), eq(StrategyTicker.SOXL), eq(TODAY)))
                .thenReturn(List.of(cappedBuy, correction));

        List<PlannedOrder> prepared = capper.prepareForAllocation(
                List.of(originalBuy), new BigDecimal("50.00"), POSITION, StrategyTicker.SOXL,
                StrategyType.INFINITE, TODAY);

        assertThat(prepared).containsExactly(cappedBuy, correction);
        verifyNoInteractions(orderPort, orderPlanner);
    }

    @Test
    void prepareForAllocation_privacyCap_changesOnlyExceedingBuyPrices() {
        PlannedOrder exceedingBuy = buy("40.00", 5).toPlanned();
        PlannedOrder sell = sell("45.00", 2).toPlanned();
        PlannedOrder withinCapBuy = buy("28.00", 3).toPlanned();
        when(privacyType.capBuyOrders(eq(List.of(exceedingBuy, withinCapBuy)), eq(new BigDecimal("31.50")),
                eq(PlanState.NONE), eq(StrategyTicker.SOXL), eq(TODAY)))
                .thenReturn(List.of(exceedingBuy.withPrice(new BigDecimal("31.50")), withinCapBuy));

        List<PlannedOrder> prepared = capper.prepareForAllocation(
                List.of(exceedingBuy, sell, withinCapBuy), new BigDecimal("30.00"), PlanState.NONE, StrategyTicker.SOXL,
                StrategyType.PRIVACY, TODAY);

        assertThat(prepared.getFirst().price()).isEqualByComparingTo("31.50");
        assertThat(prepared.getFirst().quantity()).isEqualTo(5);
        assertThat(prepared.get(1)).isSameAs(sell);
        assertThat(prepared.get(2)).isSameAs(withinCapBuy);
        verifyNoInteractions(orderPort, orderPlanner);
    }

    @Test
    void prepareForAllocation_noCapReturnsOriginalOrders() {
        // cap = 50 × 1.05 = 52.50 — BUY 50.00는 cap 이하라 캡 재산정 자체가 트리거되지 않는다
        List<PlannedOrder> orders = List.of(buy("50.00", 1).toPlanned(), sell("70.00", 1).toPlanned());

        List<PlannedOrder> prepared = capper.prepareForAllocation(
                orders, new BigDecimal("50.00"), POSITION, StrategyTicker.SOXL, StrategyType.INFINITE, TODAY);

        assertThat(prepared).isSameAs(orders);
        verifyNoInteractions(orderPort, orderPlanner);
        verify(infiniteType, never()).capBuyOrders(any(), any(), any(), any(), any());
    }

    @Test
    void prepareForAllocation_currentPriceNull_returnsOriginalOrders() {
        List<PlannedOrder> orders = List.of(buy("60.00", 1).toPlanned(), sell("70.00", 1).toPlanned());

        List<PlannedOrder> prepared = capper.prepareForAllocation(
                orders, null, POSITION, StrategyTicker.SOXL, StrategyType.INFINITE, TODAY);

        assertThat(prepared).isSameAs(orders);
        verifyNoInteractions(orderPort, orderPlanner);
        // setUp()의 CycleOrderStrategies 조립이 이미 각 mock의 cycleType()을 1회 호출해두므로
        // verifyNoInteractions(infiniteType) 대신 capBuyOrders 미호출만 좁혀서 검증한다
        verify(infiniteType, never()).capBuyOrders(any(), any(), any(), any(), any());
    }

    @Test
    void prepareForAllocation_vrCap_returnsCappedBuysWithoutPersistence() {
        PlannedOrder originalBuy = buy("8500.00", 1).toPlanned();
        PlannedOrder sell = sell("11500.00", 1).toPlanned();
        PlannedOrder cappedBuy = buy("525.00", 2).toPlanned();
        when(vrType.capBuyOrders(eq(List.of(originalBuy)), eq(new BigDecimal("52.50")),
                eq(VR_POSITION), eq(StrategyTicker.TQQQ), eq(TODAY)))
                .thenReturn(List.of(cappedBuy));

        List<PlannedOrder> prepared = capper.prepareForAllocation(
                List.of(originalBuy, sell), new BigDecimal("50.00"), VR_POSITION, StrategyTicker.TQQQ,
                StrategyType.VR, TODAY);

        assertThat(prepared).containsExactly(cappedBuy, sell);
        verifyNoInteractions(orderPort, orderPlanner);
    }

    // 리버스 쿼터매수 실제 plan — 보유 100주·원장 1000(쿼터 예산 250)·별지점 100 → LOC BUY 99.99 × 2주
    private static CycleOrderStrategy.OrderPlan reversePlan(InfiniteCycleOrderStrategy strategy) {
        AccountBalance balance = new AccountBalance(new BigDecimal("100"), new BigDecimal("10.00"), new BigDecimal("1000.00"));
        InfiniteInput inputs = new InfiniteInput(
                20, new BigDecimal("50.00"), new BigDecimal("100.00"), true, false);
        return strategy.plan(new PlanCommon(balance, StrategyTicker.SOXL, TODAY, null), inputs).orElseThrow();
    }

    @Test
    @DisplayName("CQ-30: 리버스 쿼터매수 BUY가 cap(현재가×1.05) 초과면 가격은 cap, 수량은 쿼터 예산 ÷ cap으로 재산정한다")
    void reverseQuotaBuy_exceedingCap_capsPriceAndRecomputesQuantity() {
        // 실제 InfiniteCycleOrderStrategy + 실제 ReverseInfiniteStrategy 산출 주문 사용 (mock 아님)
        InfiniteCycleOrderStrategy realInfinite = new InfiniteCycleOrderStrategy(new InfiniteStrategy(), new ReverseInfiniteStrategy());
        CycleOrderStrategy.OrderPlan plan = reversePlan(realInfinite);
        PlannedOrder reverseBuy = plan.orders().stream()
                .filter(o -> ReverseInfiniteStrategy.LOC_BUY_LEG.equals(o.orderLeg())).findFirst().orElseThrow();
        assertThat(reverseBuy.price()).isEqualByComparingTo("99.99");
        assertThat(reverseBuy.quantity()).isEqualTo(2);

        // 리버스 plan도 캡 재산정용 position을 싣는다 → 접수 직전 재캡(capIfNeeded) 대상, 미리보기 표시용 position은 null
        assertThat(realInfinite.needsCapCheck(plan.state())).isTrue();
        assertThat(plan.state()).isInstanceOf(PlanState.ReverseInfinite.class);
        assertThat(plan.displayPosition()).isNull();

        CycleOrderStrategies real = new CycleOrderStrategies(List.of(realInfinite));
        BuyOrderPriceCapper realCapper = new BuyOrderPriceCapper(orderPort, orderPlanner, real, strategyCyclePort);

        // 현재가 50 → cap 52.50, 수량 = floor(250 / 52.50) = 4
        List<PlannedOrder> prepared = realCapper.prepareForAllocation(
                plan.orders(), new BigDecimal("50.00"), plan.state(), StrategyTicker.SOXL, StrategyType.INFINITE, TODAY);

        PlannedOrder cappedBuy = prepared.stream()
                .filter(o -> ReverseInfiniteStrategy.LOC_BUY_LEG.equals(o.orderLeg())).findFirst().orElseThrow();
        assertThat(cappedBuy.price()).isEqualByComparingTo("52.50");
        assertThat(cappedBuy.quantity()).isEqualTo(4);
        // LOC 매도(별지점)는 그대로
        PlannedOrder sell = prepared.stream()
                .filter(o -> ReverseInfiniteStrategy.LOC_SELL_LEG.equals(o.orderLeg())).findFirst().orElseThrow();
        assertThat(sell.price()).isEqualByComparingTo("100.00");
        verifyNoInteractions(orderPort, orderPlanner);
    }

    @Test
    @DisplayName("CQ-30: 리버스 쿼터매수 BUY가 cap 이하면 가격·수량을 그대로 둔다")
    void reverseQuotaBuy_withinCap_unchanged() {
        InfiniteCycleOrderStrategy realInfinite = new InfiniteCycleOrderStrategy(new InfiniteStrategy(), new ReverseInfiniteStrategy());
        CycleOrderStrategy.OrderPlan plan = reversePlan(realInfinite);
        BuyOrderPriceCapper realCapper = new BuyOrderPriceCapper(orderPort, orderPlanner,
                new CycleOrderStrategies(List.of(realInfinite)), strategyCyclePort);

        // 현재가 100 → cap 105.00 ≥ 매수가 99.99
        List<PlannedOrder> prepared = realCapper.prepareForAllocation(
                plan.orders(), new BigDecimal("100.00"), plan.state(), StrategyTicker.SOXL, StrategyType.INFINITE, TODAY);

        assertThat(prepared).isEqualTo(plan.orders());
    }

    // ─── capIfNeeded — INFINITE/VR(전체 취소·재저장) ────────────────────────

    @Test
    void capIfNeeded_noBuyOrders_doesNothing() {
        when(orderPort.findPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(List.of());

        capper.capIfNeeded(StrategyType.INFINITE, false, TODAY, ACCOUNT, STRATEGY_CYCLE_ID,
                new BigDecimal("50.00"), POSITION, StrategyTicker.SOXL, null);

        verify(strategyCyclePort).lockForUpdate(STRATEGY_CYCLE_ID);
        verify(infiniteType, never()).capBuyOrders(any(), any(), any(), any(), any());
        verify(orderPort, never()).cancelPlanned(any());
        verify(orderPlanner, never()).savePlannedOrders(any(), any(), any());
    }

    @Test
    void capIfNeeded_allBuysWithinCap_doesNothing() {
        // cap = 50 × 1.05 = 52.50 — 모든 BUY가 cap 이하라 보정 불필요
        when(orderPort.findPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY))
                .thenReturn(List.of(buy("50.00", 18)));

        capper.capIfNeeded(StrategyType.INFINITE, false, TODAY, ACCOUNT, STRATEGY_CYCLE_ID,
                new BigDecimal("50.00"), POSITION, StrategyTicker.SOXL, null);

        verify(strategyCyclePort).lockForUpdate(STRATEGY_CYCLE_ID);
        verify(infiniteType, never()).capBuyOrders(any(), any(), any(), any(), any());
        verify(orderPort, never()).cancelPlanned(any());
        verify(orderPlanner, never()).savePlannedOrders(any(), any(), any());
    }

    @Test
    void capIfNeeded_bootstrapUnchangedResult_skipsCorrectionEntirely() {
        // VR bootstrap 등 capBuyOrders가 입력을 그대로 반환하는 경우 — 취소·재저장 전혀 발생하지 않아야 한다
        List<Order> buyOrders = List.of(buy("8500.00", 1));
        when(orderPort.findPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(buyOrders);
        List<PlannedOrder> plannedBuyOrders = buyOrders.stream().map(Order::toPlanned).toList();
        when(vrType.capBuyOrders(eq(plannedBuyOrders), any(), eq(VR_POSITION), eq(StrategyTicker.TQQQ), eq(TODAY)))
                .thenReturn(plannedBuyOrders); // 변경 없음 — bootstrap 스킵을 흉내

        capper.capIfNeeded(StrategyType.VR, false, TODAY, ACCOUNT, STRATEGY_CYCLE_ID,
                new BigDecimal("90.00"), VR_POSITION, StrategyTicker.TQQQ, null);

        verify(strategyCyclePort).lockForUpdate(STRATEGY_CYCLE_ID);
        verify(orderPort, never()).cancelPlanned(any());
        verify(orderPlanner, never()).savePlannedOrders(any(), any(), any());
    }

    @Test
    void VR_일부_단이_접수된_뒤_재캡은_남은_단의_가격만_낮추고_수량은_그대로_둔다() {
        List<Order> ladder = vrLadder();
        List<Order> remaining = ladder.subList(5, 20); // 01~05는 접수됨
        stubVrLadder(ladder, 5);

        realVrCapper().capIfNeeded(StrategyType.VR, true, TODAY, ACCOUNT, STRATEGY_CYCLE_ID,
                new BigDecimal("41.90"), LADDER_POSITION, StrategyTicker.TQQQ, null); // cap 44.00(41.90×1.05=43.995)

        // 캡보다 싼 단은 손대지 않고, 비싼 단만 취소한 뒤 같은 leg·수량으로 다시 저장한다
        List<Order> overCap = remaining.stream().filter(o -> o.price().compareTo(new BigDecimal("44.00")) > 0).toList();
        assertThat(overCap).isNotEmpty().hasSizeLessThan(remaining.size()); // 전제
        overCap.forEach(o -> verify(orderPort).cancelPlanned(o.id()));
        verify(orderPort, times(overCap.size())).cancelPlanned(any());
        verify(orderPlanner).savePlannedOrders(ordersCaptor.capture(), eq(ACCOUNT), eq(STRATEGY_CYCLE_ID));
        assertThat(ordersCaptor.getValue()).isEqualTo(overCap.stream().map(o -> o.toPlanned().withPrice(new BigDecimal("44.00"))).toList());
    }

    @Test
    void VR_접수된_단을_모두_취소한_뒤의_재캡은_취소한_단을_되살리지_않는다() {
        List<Order> ladder = vrLadder();
        List<Order> remaining = ladder.subList(5, 20);
        when(orderPort.findAtOpenPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(remaining);
        when(orderPort.findPlannedOrPlacedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(remaining);
        when(orderPort.findCancelledByCycleAndDate(STRATEGY_CYCLE_ID, TODAY))
                .thenReturn(ladder.subList(0, 5).stream().map(o -> o.withPlaced("ORD-" + o.orderLeg())).toList());

        realVrCapper().capIfNeeded(StrategyType.VR, true, TODAY, ACCOUNT, STRATEGY_CYCLE_ID,
                new BigDecimal("41.90"), LADDER_POSITION, StrategyTicker.TQQQ, null);

        verify(orderPlanner).savePlannedOrders(ordersCaptor.capture(), eq(ACCOUNT), eq(STRATEGY_CYCLE_ID));
        assertThat(ordersCaptor.getValue()).allSatisfy(o -> assertThat(o.quantity()).isEqualTo(1))
                .extracting(PlannedOrder::orderLeg).doesNotContain("VR_BUY_01", "VR_BUY_05").contains("VR_BUY_06");
    }

    @Test
    void VR_접수된_단이_없으면_재캡은_사다리를_다시_만든다() {
        List<Order> ladder = vrLadder();
        stubVrLadder(ladder, 0);

        realVrCapper().capIfNeeded(StrategyType.VR, true, TODAY, ACCOUNT, STRATEGY_CYCLE_ID,
                new BigDecimal("41.90"), LADDER_POSITION, StrategyTicker.TQQQ, null);

        verify(orderPort, times(20)).cancelPlanned(any());
        verify(orderPlanner).savePlannedOrders(ordersCaptor.capture(), eq(ACCOUNT), eq(STRATEGY_CYCLE_ID));
        assertThat(ordersCaptor.getValue()).hasSizeLessThan(20); // 같은 캡 가격 단이 병합된다
        assertThat(ordersCaptor.getValue().stream().mapToInt(PlannedOrder::quantity).sum()).isEqualTo(20);
    }

    @Test
    void VR_마감_첫_매수만_접수됐으면_개장_사다리_재캡은_사다리를_다시_만든다() {
        List<Order> ladder = vrLadder();
        Order bootstrap = anOrder().accountId(null).strategyCycleId(STRATEGY_CYCLE_ID).tradeDate(TODAY)
                .timing(OrderTiming.AT_CLOSE).orderLeg("VR_BUY_01").quantity(BigDecimal.ONE).price(new BigDecimal("50.00")).status(OrderStatus.PLACED).build();
        when(orderPort.findAtOpenPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(ladder);
        when(orderPort.findPlannedOrPlacedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY))
                .thenReturn(Stream.concat(ladder.stream(), Stream.of(bootstrap)).toList());

        realVrCapper().capIfNeeded(StrategyType.VR, true, TODAY, ACCOUNT, STRATEGY_CYCLE_ID,
                new BigDecimal("41.90"), LADDER_POSITION, StrategyTicker.TQQQ, null);

        verify(orderPort, times(20)).cancelPlanned(any()); // 시점이 다른 매수는 "일부 접수"로 보지 않는다
    }

    // 보유 100·V 6000·밴드 15% — 51.00부터 42.86까지 1주씩 20단
    static final VrPosition LADDER_POSITION = new VrPosition(
            new AccountBalance(100, new BigDecimal("50.00"), new BigDecimal("50000.00")),
            new BigDecimal("6000.00"), new BigDecimal("15.00"), new BigDecimal("50000.00"), BigDecimal.ZERO, 0);

    private List<Order> vrLadder() {
        return new VrStrategy().buildOrders(LADDER_POSITION, StrategyTicker.TQQQ, new BigDecimal("50.00"), TODAY).stream()
                .filter(o -> o.direction() == OrderDirection.BUY)
                .map(o -> anOrder().accountId(null).strategyCycleId(STRATEGY_CYCLE_ID).tradeDate(TODAY).ticker(o.ticker())
                        .orderType(o.orderType()).timing(o.timing()).orderLeg(o.orderLeg())
                        .quantity(BigDecimal.valueOf(o.quantity())).price(o.price()).build())
                .toList();
    }

    // 앞쪽 placedCount단은 접수됨, 나머지는 PLANNED
    private void stubVrLadder(List<Order> ladder, int placedCount) {
        when(orderPort.findAtOpenPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(ladder.subList(placedCount, ladder.size()));
        when(orderPort.findPlannedOrPlacedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(ladder);
    }

    private BuyOrderPriceCapper realVrCapper() {
        return new BuyOrderPriceCapper(orderPort, orderPlanner,
                new CycleOrderStrategies(List.of(new VrCycleOrderStrategy(new VrStrategy()))), strategyCyclePort);
    }

    @Test
    void 평단_매수가_접수된_뒤_재캡이_병합으로_바뀌면_남은_별지점_매수의_가격만_낮춘다() {
        // 실제 커널 — AVG 9주@$60 접수 뒤 REF만 남은 상태에서 캡이 낮아져 MERGED로 바뀐다
        InfinitePosition early = new InfinitePosition(
                new AccountBalance(10, new BigDecimal("60.00"), new BigDecimal("20000")), StrategyTicker.SOXL, new BigDecimal("60.00"), 20);
        BuyOrderPriceCapper wired = realInfiniteCapper();
        Order placedAvg = leg("INFINITE_EARLY_AVG_BUY", OrderStatus.PLACED);
        Order plannedRef = leg("INFINITE_EARLY_REF_BUY", OrderStatus.PLANNED);
        when(orderPort.findPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(List.of(plannedRef));
        when(orderPort.findPlannedOrPlacedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(List.of(placedAvg, plannedRef));

        // 총액이 늘지 않으므로 예산(null)을 묻지 않고 반영한다
        boolean needsBudget = wired.capIfNeeded(StrategyType.INFINITE, false, TODAY, ACCOUNT, STRATEGY_CYCLE_ID,
                new BigDecimal("40.00"), early, StrategyTicker.SOXL, null);

        assertThat(needsBudget).isFalse();
        verify(orderPlanner).savePlannedOrders(ordersCaptor.capture(), eq(ACCOUNT), eq(STRATEGY_CYCLE_ID));
        assertThat(ordersCaptor.getValue()).containsExactly(plannedRef.toPlanned().withPrice(new BigDecimal("42.00")));
    }

    @Test
    void 기본_매수가_모두_접수된_뒤_보정_매수만_남으면_캡을_넘는_보정의_가격만_낮춘다() {
        // 실제 커널 — 단위금액 $1000, 계획 때도 캡이 걸려 ①② 8주씩 접수된 뒤 보정 3건($58.82·$55.55·$52.63)만 남고 현재가가 $53으로 내려 cap $55.65
        InfinitePosition early = new InfinitePosition(
                new AccountBalance(10, new BigDecimal("60.00"), new BigDecimal("19400")), StrategyTicker.SOXL, new BigDecimal("60.00"), 20);
        BuyOrderPriceCapper wired = realInfiniteCapper();
        Order placedAvg = leg("INFINITE_EARLY_AVG_BUY", OrderStatus.PLACED);
        Order placedRef = leg("INFINITE_EARLY_REF_BUY", OrderStatus.PLACED);
        List<Order> corrections = List.of(correction(1, "58.82"), correction(2, "55.55"), correction(3, "52.63"));
        when(orderPort.findPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(corrections);
        when(orderPort.findPlannedOrPlacedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY))
                .thenReturn(Stream.concat(Stream.of(placedAvg, placedRef), corrections.stream()).toList());

        // 총액이 줄기만 하므로 예산(null)을 묻지 않는다
        boolean needsBudget = wired.capIfNeeded(StrategyType.INFINITE, false, TODAY, ACCOUNT, STRATEGY_CYCLE_ID,
                new BigDecimal("53.00"), early, StrategyTicker.SOXL, null);

        assertThat(needsBudget).isFalse();
        // 캡을 넘는 01만 같은 leg·수량으로 다시 저장하고, 접수된 기본 매수는 다시 만들지 않는다
        verify(orderPlanner).savePlannedOrders(ordersCaptor.capture(), eq(ACCOUNT), eq(STRATEGY_CYCLE_ID));
        assertThat(ordersCaptor.getValue()).containsExactly(corrections.getFirst().toPlanned().withPrice(new BigDecimal("55.65")));
        verify(orderPort).cancelPlanned(corrections.getFirst().id());
        verify(orderPort, times(1)).cancelPlanned(any());
    }

    @Test
    void 투자금_추가로_리버스가_풀린_뒤_남은_쿼터매수는_예산을_묻지_않고_가격만_낮춘다() {
        // 실제 커널 — 예수금 $4,000에서 저장된 쿼터매수가 남은 채 $20,000 추가, 현재가 $80 → cap $84.00
        InfinitePosition released = new InfinitePosition(
                new AccountBalance(10, new BigDecimal("100.00"), new BigDecimal("24000")), StrategyTicker.SOXL, new BigDecimal("80.00"), 20);
        Order quotaBuy = anOrder().accountId(null).strategyCycleId(STRATEGY_CYCLE_ID).tradeDate(TODAY)
                .orderLeg(ReverseInfiniteStrategy.LOC_BUY_LEG).quantity(BigDecimal.TEN).price(new BigDecimal("99.99")).build();
        when(orderPort.findPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(List.of(quotaBuy));
        when(orderPort.findPlannedOrPlacedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(List.of(quotaBuy));

        boolean needsBudget = realInfiniteCapper().capIfNeeded(StrategyType.INFINITE, false, TODAY, ACCOUNT, STRATEGY_CYCLE_ID,
                new BigDecimal("80.00"), released, StrategyTicker.SOXL, null);

        assertThat(needsBudget).isFalse();
        verify(orderPort).cancelPlanned(quotaBuy.id());
        verify(orderPlanner).savePlannedOrders(ordersCaptor.capture(), eq(ACCOUNT), eq(STRATEGY_CYCLE_ID));
        assertThat(ordersCaptor.getValue()).containsExactly(quotaBuy.toPlanned().withPrice(new BigDecimal("84.00")));
    }

    private Order correction(int index, String price) {
        return anOrder().accountId(null).strategyCycleId(STRATEGY_CYCLE_ID).tradeDate(TODAY)
                .orderLeg("INFINITE_CORRECTION_0" + index).quantity(BigDecimal.ONE).price(new BigDecimal(price)).build();
    }

    private BuyOrderPriceCapper realInfiniteCapper() {
        return new BuyOrderPriceCapper(orderPort, orderPlanner,
                new CycleOrderStrategies(List.of(new InfiniteCycleOrderStrategy(new InfiniteStrategy(), new ReverseInfiniteStrategy()))), strategyCyclePort);
    }

    @Test
    void capIfNeeded_avgLegAlreadyPlaced_doesNotResaveAvgLeg() {
        // AVG는 이미 PLACED, REF·보정만 PLANNED — 재캡이 AVG leg를 다시 만들어도 중복 저장하면 안 된다
        Order placedAvg = leg("INFINITE_EARLY_AVG_BUY", OrderStatus.PLACED);
        Order plannedRef = leg("INFINITE_EARLY_REF_BUY", OrderStatus.PLANNED);
        when(orderPort.findPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(List.of(plannedRef));
        when(orderPort.findPlannedOrPlacedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(List.of(placedAvg, plannedRef));
        PlannedOrder cappedAvg = buy("52.50", 9).withLeg("INFINITE_EARLY_AVG_BUY").toPlanned();
        PlannedOrder cappedRef = buy("52.50", 9).withLeg("INFINITE_EARLY_REF_BUY").toPlanned();
        when(infiniteType.capBuyOrders(any(), any(), any(), any(), any())).thenReturn(List.of(cappedAvg, cappedRef));

        capper.capIfNeeded(StrategyType.INFINITE, false, TODAY, ACCOUNT, STRATEGY_CYCLE_ID,
                new BigDecimal("50.00"), POSITION, StrategyTicker.SOXL, new BigDecimal("100000"));

        verify(orderPlanner).savePlannedOrders(ordersCaptor.capture(), eq(ACCOUNT), eq(STRATEGY_CYCLE_ID));
        assertThat(ordersCaptor.getValue()).containsExactly(cappedRef);
    }

    @Test
    void capIfNeeded_shapeConflictsWithPlacedLeg_keepsRemainingOrderAtCapPrice() {
        // AVG는 이미 PLACED, 재캡이 ①②를 병합 — 1회분을 다시 사지도, 남은 REF를 잃지도 않고 가격만 캡으로 낮춘다
        Order placedAvg = leg("INFINITE_EARLY_AVG_BUY", OrderStatus.PLACED);
        Order plannedRef = leg("INFINITE_EARLY_REF_BUY", OrderStatus.PLANNED);
        when(orderPort.findPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(List.of(plannedRef));
        when(orderPort.findPlannedOrPlacedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(List.of(placedAvg, plannedRef));
        when(infiniteType.capBuyOrders(any(), any(), any(), any(), any()))
                .thenReturn(List.of(buy("52.50", 18).withLeg("INFINITE_EARLY_MERGED_BUY").toPlanned()));
        when(infiniteType.conflictsWithExisting(any(), any())).thenReturn(true);

        capper.capIfNeeded(StrategyType.INFINITE, false, TODAY, ACCOUNT, STRATEGY_CYCLE_ID,
                new BigDecimal("50.00"), POSITION, StrategyTicker.SOXL, new BigDecimal("100000"));

        verify(orderPort).cancelPlanned(plannedRef.id());
        verify(orderPlanner).savePlannedOrders(ordersCaptor.capture(), eq(ACCOUNT), eq(STRATEGY_CYCLE_ID));
        assertThat(ordersCaptor.getValue()).containsExactly(plannedRef.toPlanned().withPrice(new BigDecimal("52.50")));
    }

    @Test
    void buysExceedCap_delegatesToStrategyAndPersistsResult() {
        // cap = 50 × 1.05 = 52.50
        List<Order> buyOrders = List.of(buy("60.00", 1), buy("52.00", 1));
        when(orderPort.findPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(buyOrders);
        List<PlannedOrder> plannedBuyOrders = buyOrders.stream().map(Order::toPlanned).toList();
        List<PlannedOrder> capped = List.of(buy("52.50", 9).toPlanned(), buy("52.00", 11).toPlanned());
        when(infiniteType.capBuyOrders(eq(plannedBuyOrders), any(), eq(POSITION), eq(StrategyTicker.SOXL), eq(TODAY)))
                .thenReturn(capped);

        // 재캡 총액(1044.50)이 원본(112.00)보다 커지므로 live 예산이 필요 — 충분한 예산이면 재캡 결과 그대로 반영
        boolean budgetRequired = capper.capIfNeeded(StrategyType.INFINITE, false, TODAY, ACCOUNT, STRATEGY_CYCLE_ID,
                new BigDecimal("50.00"), POSITION, StrategyTicker.SOXL, new BigDecimal("10000.00"));

        assertThat(budgetRequired).isFalse();
        InOrder inOrder = inOrder(strategyCyclePort, orderPort, orderPlanner);
        inOrder.verify(strategyCyclePort).lockForUpdate(STRATEGY_CYCLE_ID);
        inOrder.verify(orderPort).findPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY);
        inOrder.verify(orderPort, times(2)).cancelPlanned(isNull()); // 테스트 buy()의 id=null
        inOrder.verify(orderPlanner).savePlannedOrders(any(), eq(ACCOUNT), eq(STRATEGY_CYCLE_ID));

        verify(orderPlanner).savePlannedOrders(ordersCaptor.capture(), eq(ACCOUNT), eq(STRATEGY_CYCLE_ID));
        assertThat(ordersCaptor.getValue()).isEqualTo(capped);
    }

    @Test
    void cappedResultEmpty_deletesWithoutSaving() {
        List<Order> buyOrders = List.of(buy("200.00", 1));
        when(orderPort.findPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(buyOrders);
        List<PlannedOrder> plannedBuyOrders = buyOrders.stream().map(Order::toPlanned).toList();
        when(infiniteType.capBuyOrders(eq(plannedBuyOrders), any(), eq(POSITION), eq(StrategyTicker.SOXL), eq(TODAY)))
                .thenReturn(List.of());

        capper.capIfNeeded(StrategyType.INFINITE, false, TODAY, ACCOUNT, STRATEGY_CYCLE_ID,
                new BigDecimal("50.00"), POSITION, StrategyTicker.SOXL, null);

        verify(strategyCyclePort).lockForUpdate(STRATEGY_CYCLE_ID);
        verify(orderPort).cancelPlanned(isNull());
        verify(orderPlanner, never()).savePlannedOrders(any(), any(), any());
    }

    // ─── capIfNeeded — PRIVACY(개별 취소·재저장) ─────────────────────────────

    @Test
    void capPrivacyIfNeeded_buysExceedCap_capsToCurrentPriceX105KeepingQuantity() {
        // currentPrice=30, cap=31.50 — FIDA 가격 40.00만 cap 초과, 28.00은 cap 이하라 그대로 유지
        List<Order> buyOrders = List.of(buy("40.00", 5), buy("28.00", 3));
        when(orderPort.findPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(buyOrders);
        List<PlannedOrder> plannedBuyOrders = buyOrders.stream().map(Order::toPlanned).toList();
        PlannedOrder cappedFirst = plannedBuyOrders.getFirst().withPrice(new BigDecimal("31.50"));
        when(privacyType.capBuyOrders(eq(plannedBuyOrders), eq(new BigDecimal("31.50")), eq(PlanState.NONE), eq(StrategyTicker.SOXL), eq(TODAY)))
                .thenReturn(List.of(cappedFirst, plannedBuyOrders.get(1))); // 두 번째는 변경 없음(동일 값)

        capper.capIfNeeded(StrategyType.PRIVACY, false, TODAY, ACCOUNT, STRATEGY_CYCLE_ID,
                new BigDecimal("30.00"), PlanState.NONE, StrategyTicker.SOXL, null);

        InOrder inOrder = inOrder(strategyCyclePort, orderPort, orderPlanner);
        inOrder.verify(strategyCyclePort).lockForUpdate(STRATEGY_CYCLE_ID);
        inOrder.verify(orderPort).findPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY);
        inOrder.verify(orderPort, times(1)).cancelPlanned(isNull()); // 40.00짜리 1건만 취소
        inOrder.verify(orderPlanner).savePlannedOrders(any(), eq(ACCOUNT), eq(STRATEGY_CYCLE_ID));

        verify(orderPlanner).savePlannedOrders(ordersCaptor.capture(), eq(ACCOUNT), eq(STRATEGY_CYCLE_ID));
        List<PlannedOrder> saved = ordersCaptor.getValue();
        assertThat(saved).hasSize(1);
        assertThat(saved.getFirst().price()).isEqualByComparingTo("31.50");
        assertThat(saved.getFirst().quantity()).isEqualTo(5);
    }

    @Test
    void capPrivacyIfNeeded_allBuysWithinCap_doesNothing() {
        when(orderPort.findPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY))
                .thenReturn(List.of(buy("50.00", 5)));

        capper.capIfNeeded(StrategyType.PRIVACY, false, TODAY, ACCOUNT, STRATEGY_CYCLE_ID,
                new BigDecimal("50.00"), PlanState.NONE, StrategyTicker.SOXL, null);

        verify(strategyCyclePort).lockForUpdate(STRATEGY_CYCLE_ID);
        verify(privacyType, never()).capBuyOrders(any(), any(), any(), any(), any());
        verify(orderPort, never()).cancelPlanned(any());
        verify(orderPlanner, never()).savePlannedOrders(any(), any(), any());
    }

    // ─── capIfNeeded — live 예산 가드(재캡 총액 증가 시) ─────────────────────

    @Test
    void capIfNeeded_totalIncreasesWithoutBudget_requestsBudgetWithoutPersisting() {
        // 원본 60×1=60 → 재캡 52.5×2=105 — 총액 증가인데 예산이 없으면 반영하지 않고 호출부에 live 예산을 요청한다
        List<Order> buyOrders = List.of(buy("60.00", 1));
        when(orderPort.findPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(buyOrders);
        when(infiniteType.capBuyOrders(any(), any(), eq(POSITION), eq(StrategyTicker.SOXL), eq(TODAY)))
                .thenReturn(List.of(buy("52.50", 2).toPlanned()));

        boolean budgetRequired = capper.capIfNeeded(StrategyType.INFINITE, false, TODAY, ACCOUNT, STRATEGY_CYCLE_ID,
                new BigDecimal("50.00"), POSITION, StrategyTicker.SOXL, null);

        assertThat(budgetRequired).isTrue();
        verify(orderPort, never()).cancelPlanned(any());
        verify(orderPlanner, never()).savePlannedOrders(any(), any(), any());
    }

    @Test
    void capIfNeeded_totalNotIncreased_appliesWithoutBudget() {
        // 원본 60×2=120 → 재캡 52.5×2=105 — 총액이 늘지 않으면 allocator 승인 범위 안이라 예산 없이 반영
        List<Order> buyOrders = List.of(buy("60.00", 2));
        when(orderPort.findPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(buyOrders);
        List<PlannedOrder> capped = List.of(buy("52.50", 2).toPlanned());
        when(infiniteType.capBuyOrders(any(), any(), eq(POSITION), eq(StrategyTicker.SOXL), eq(TODAY)))
                .thenReturn(capped);

        boolean budgetRequired = capper.capIfNeeded(StrategyType.INFINITE, false, TODAY, ACCOUNT, STRATEGY_CYCLE_ID,
                new BigDecimal("50.00"), POSITION, StrategyTicker.SOXL, null);

        assertThat(budgetRequired).isFalse();
        verify(orderPlanner).savePlannedOrders(capped, ACCOUNT, STRATEGY_CYCLE_ID);
    }

    @Test
    void capIfNeeded_overBudget_persistsFittedOrders() {
        // 원본 60×1=60, 계좌 여유 40 → 예산 100. 재캡 base 52.5 + 보정 50 = 102.5 > 100 → 보정 생략안(52.5)만 반영
        List<Order> buyOrders = List.of(buy("60.00", 1));
        when(orderPort.findPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(buyOrders);
        PlannedOrder base = buy("52.50", 1).toPlanned();
        List<PlannedOrder> capped = List.of(base, buy("50.00", 1).toPlanned());
        when(infiniteType.capBuyOrders(any(), any(), eq(POSITION), eq(StrategyTicker.SOXL), eq(TODAY)))
                .thenReturn(capped);
        when(infiniteType.fitBuysToBudget(capped, new BigDecimal("100.00"))).thenReturn(List.of(base));

        capper.capIfNeeded(StrategyType.INFINITE, false, TODAY, ACCOUNT, STRATEGY_CYCLE_ID,
                new BigDecimal("50.00"), POSITION, StrategyTicker.SOXL, new BigDecimal("40.00"));

        verify(orderPort).cancelPlanned(isNull());
        verify(orderPlanner).savePlannedOrders(List.of(base), ACCOUNT, STRATEGY_CYCLE_ID);
    }

    @Test
    void capIfNeeded_fittedStillOverBudget_keepsOriginalOrders() {
        // 예산 = 여유 0 + 원본 60 = 60. 축소안도 105 > 60 — 재캡을 생략하고 allocator가 승인한 원본을 그대로 둔다
        List<Order> buyOrders = List.of(buy("60.00", 1));
        when(orderPort.findPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY)).thenReturn(buyOrders);
        List<PlannedOrder> capped = List.of(buy("52.50", 2).toPlanned());
        when(infiniteType.capBuyOrders(any(), any(), eq(POSITION), eq(StrategyTicker.SOXL), eq(TODAY)))
                .thenReturn(capped);
        when(infiniteType.fitBuysToBudget(any(), any())).thenReturn(capped);

        capper.capIfNeeded(StrategyType.INFINITE, false, TODAY, ACCOUNT, STRATEGY_CYCLE_ID,
                new BigDecimal("50.00"), POSITION, StrategyTicker.SOXL, BigDecimal.ZERO);

        verify(orderPort, never()).cancelPlanned(any());
        verify(orderPlanner, never()).savePlannedOrders(any(), any(), any());
    }

    @Test
    void capIfNeeded_vrGapDownWithZeroFreeBudget_persistsTailTrimmedMergedRung() {
        // 실제 VR 축소 경로 — holdings=10, V=1000·밴드15% → lowerBand=850, poolLimit=230
        // 원본 사다리 85.00 + 77.27 = 162.27(70.83 추가 시 230 초과). 갭다운 현재가 50 → cap 52.50
        // 재캡 사다리 52.50×4 = 210 > 원본 → 여유 0(live 실패)이면 예산 = 원본 162.27 → 병합 단을 3주로 줄여 157.50
        VrPosition position = new VrPosition(
                new AccountBalance(10, new BigDecimal("100.00"), new BigDecimal("5000.00")),
                new BigDecimal("1000.00"), new BigDecimal("15.00"), new BigDecimal("230.00"), BigDecimal.ZERO, 0);
        BuyOrderPriceCapper realVrCapper = new BuyOrderPriceCapper(orderPort, orderPlanner,
                new CycleOrderStrategies(List.of(new VrCycleOrderStrategy(new VrStrategy()))), strategyCyclePort);
        when(orderPort.findPlannedByCycleAndDate(STRATEGY_CYCLE_ID, TODAY))
                .thenReturn(List.of(ladderBuy("85.00"), ladderBuy("77.27")));

        realVrCapper.capIfNeeded(StrategyType.VR, false, TODAY, ACCOUNT, STRATEGY_CYCLE_ID,
                new BigDecimal("50.00"), position, StrategyTicker.TQQQ, BigDecimal.ZERO);

        verify(orderPlanner).savePlannedOrders(ordersCaptor.capture(), eq(ACCOUNT), eq(STRATEGY_CYCLE_ID));
        assertThat(ordersCaptor.getValue()).singleElement().satisfies(order -> {
            assertThat(order.quantity()).isEqualTo(3);
            assertThat(order.price()).isEqualByComparingTo("52.50");
            assertThat(order.orderLeg()).isEqualTo("VR_BUY_01");
        });
    }

    private Order ladderBuy(String price) {
        return anOrder()
                .id(null)
                .accountId(null)
                .strategyCycleId(null)
                .tradeDate(TODAY)
                .ticker(StrategyTicker.TQQQ)
                .orderType(OrderType.LIMIT)
                .timing(OrderTiming.AT_OPEN)
                .quantity(BigDecimal.valueOf(1))
                .price(new BigDecimal(price))
                .build();
    }
}
