package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.model.InfinitePosition;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.tradingcore.matching.domain.model.VrPosition;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.InfiniteCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.InfiniteStrategy;
import com.kista.tradingcore.matching.domain.strategy.ReverseInfiniteStrategy;
import com.kista.tradingcore.matching.domain.strategy.VrCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.VrStrategy;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static com.kista.tradingcore.support.TradingFixtures.anOrder;
import static org.assertj.core.api.Assertions.assertThat;

// 접수 도중 끊긴 뒤 가격이 달라진 재실행 — 실제 커널로 1차 주문과 재실행 후보를 만들어 이미 산 몫을 다시 사지 않는지 본다
class TradingOrderSlotsTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 22);

    private final InfiniteCycleOrderStrategy infinite =
            new InfiniteCycleOrderStrategy(new InfiniteStrategy(), new ReverseInfiniteStrategy());
    private final VrCycleOrderStrategy vr = new VrCycleOrderStrategy(new VrStrategy());

    // 전반(보유 10주·평단 $50) — 평단가 매수와 별지점 매수가 다른 가격이다
    private final InfinitePosition early = new InfinitePosition(
            new AccountBalance(10, new BigDecimal("50.00"), new BigDecimal("20000")), StrategyTicker.SOXL, new BigDecimal("50.00"), 20);
    private final VrPosition vrPosition = new VrPosition(
            new AccountBalance(100, new BigDecimal("50.00"), new BigDecimal("50000.00")),
            new BigDecimal("6000.00"), new BigDecimal("15.00"), new BigDecimal("50000.00"), BigDecimal.ZERO, 0);

    @Test
    void 무한매수_병합_매수가_접수됐으면_가격이_올라_갈라진_평단_별지점_매수를_다시_만들지_않는다() {
        List<PlannedOrder> first = infiniteBuys("45.00");
        assertThat(legs(first)).contains("INFINITE_EARLY_MERGED_BUY"); // 전제 — 캡이 두 가격보다 낮아 병합
        List<PlannedOrder> rerun = infiniteBuys("100.00");
        assertThat(legs(rerun)).contains("INFINITE_EARLY_AVG_BUY", "INFINITE_EARLY_REF_BUY"); // 전제 — 다시 갈라짐

        assertThat(TradingOrderSlots.creatable(infinite, rerun, placed(first), early)).isEmpty();
    }

    @Test
    void 무한매수_평단_별지점_매수가_모두_접수됐으면_병합_매수를_다시_만들지_않는다() {
        assertThat(TradingOrderSlots.creatable(infinite, infiniteBuys("45.00"), placed(infiniteBuys("100.00")), early)).isEmpty();
    }

    @Test
    void 무한매수_한쪽만_접수된_채_병합으로_바뀌면_나머지를_더_사지_않는다() {
        List<PlannedOrder> avgOnly = infiniteBuys("100.00").stream().filter(o -> o.orderLeg().equals("INFINITE_EARLY_AVG_BUY")).toList();

        assertThat(TradingOrderSlots.creatable(infinite, infiniteBuys("45.00"), placed(avgOnly), early)).isEmpty();
    }

    @Test
    void 무한매수_같은_구성에서_빠진_매수와_보정은_그대로_보충한다() {
        List<PlannedOrder> all = infiniteBuys("100.00");
        List<PlannedOrder> live = all.stream()
                .filter(o -> !o.orderLeg().equals("INFINITE_EARLY_REF_BUY") && !o.orderLeg().equals("INFINITE_CORRECTION_02")).toList();

        assertThat(legs(TradingOrderSlots.creatable(infinite, all, placed(live), early)))
                .containsExactlyInAnyOrder("INFINITE_EARLY_REF_BUY", "INFINITE_CORRECTION_02");
    }

    @Test
    void 무한매수_리버스_매도가_접수된_날_일반모드로_풀리면_일반_매도와_매수를_더_내지_않는다() {
        PlannedOrder reverseSell = PlannedOrder.of(TODAY, StrategyTicker.SOXL, OrderType.LOC, OrderDirection.SELL, 1, new BigDecimal("55.00"), "REVERSE_INFINITE_LOC_SELL");
        List<PlannedOrder> normal = new InfiniteStrategy().buildOrders(early, TODAY);
        assertThat(legs(normal)).contains("INFINITE_LOC_SELL", "INFINITE_LIMIT_SELL"); // 전제 — 마감 매도와 개장 매도가 모두 있다

        // 개장 매도(지정가)는 시점이 다른 별개 주문이라 남는다
        assertThat(legs(TradingOrderSlots.creatable(infinite, normal, placed(List.of(reverseSell)), early))).containsExactly("INFINITE_LIMIT_SELL");
    }

    @Test
    void VR_병합된_사다리가_접수됐으면_가격이_올라_늘어난_단을_다시_사지_않는다() {
        List<PlannedOrder> first = vrLadder("47.00");
        List<PlannedOrder> rerun = vrLadder("100.00");
        assertThat(rerun).hasSizeGreaterThan(first.size()); // 전제 — 병합이 풀려 단 번호가 늘어난다

        assertThat(TradingOrderSlots.creatable(vr, rerun, placed(first), vrPosition)).isEmpty();
    }

    @Test
    void VR_같은_사다리에서_빠진_단은_그대로_보충한다() {
        List<PlannedOrder> all = vrLadder("100.00");
        List<PlannedOrder> live = all.stream().filter(o -> !o.orderLeg().equals("VR_BUY_03")).toList();

        assertThat(legs(TradingOrderSlots.creatable(vr, all, placed(live), vrPosition))).containsExactly("VR_BUY_03");
    }

    @Test
    void VR_사다리가_바뀐_재실행은_빠진_수량까지만_보충한다() {
        List<PlannedOrder> first = vrLadder("47.00");
        List<PlannedOrder> live = first.stream().filter(o -> !o.orderLeg().equals("VR_BUY_03")).toList(); // 1주 거절됨

        List<PlannedOrder> fresh = TradingOrderSlots.creatable(vr, vrLadder("100.00"), placed(live), vrPosition);

        assertThat(quantity(fresh)).isEqualTo(1);
        assertThat(quantity(live) + quantity(fresh)).isEqualTo(quantity(first));
    }

    @Test
    void VR_보충분은_사이클_매수_한도를_넘지_않는다() {
        // 보유 1·V 118·밴드 15%·한도 $120 — 1주@100.30 접수 뒤 캡 40이면 사다리가 40×2 + 33.43이 된다
        VrPosition small = new VrPosition(new AccountBalance(1, new BigDecimal("50.00"), new BigDecimal("1000.00")),
                new BigDecimal("118.00"), new BigDecimal("15.00"), new BigDecimal("120.00"), BigDecimal.ZERO, 0);
        List<PlannedOrder> first = buys(new VrStrategy().buildOrders(small, StrategyTicker.TQQQ, new BigDecimal("50.00"), TODAY));
        assertThat(AccountBalance.buyTotal(first)).isEqualByComparingTo("100.30"); // 전제
        List<PlannedOrder> rerun = vr.capBuyOrders(first, new BigDecimal("40.00"), small, StrategyTicker.TQQQ, TODAY);
        assertThat(quantity(rerun)).isEqualTo(3); // 전제 — 수량 상한만으로는 2주를 더 낼 수 있다

        assertThat(TradingOrderSlots.creatable(vr, rerun, placed(first), small)).isEmpty();
    }

    @Test
    void VR_접수_뒤_취소한_단은_다른_단이_살아_있으면_되살리지_않는다() {
        List<PlannedOrder> all = vrLadder("100.00");
        List<Order> open = placed(all.subList(5, all.size()));

        List<Order> existing = TradingOrderSlots.withCancelledRungs(StrategyType.VR, open, () -> placed(all.subList(0, 5)));

        assertThat(TradingOrderSlots.creatable(vr, all, existing, vrPosition)).isEmpty();
        assertThat(TradingOrderSlots.creatable(vr, vrLadder("47.00"), existing, vrPosition)).isEmpty(); // 캡이 바뀌어도
    }

    @Test
    void VR_모두_취소된_날의_재실행은_사다리를_새로_낸다() {
        List<PlannedOrder> all = vrLadder("100.00");

        List<Order> existing = TradingOrderSlots.withCancelledRungs(StrategyType.VR, List.of(), () -> placed(all));

        assertThat(TradingOrderSlots.creatable(vr, all, existing, vrPosition)).isEqualTo(all);
    }

    // 정지 때 이미 체결된 단은 PLACED로 남는다 — 개별 취소와 구분할 수 없어 덜 사는 쪽을 택한다
    @Test
    void VR_한_단이라도_열려_있으면_나머지가_모두_취소됐어도_새로_내지_않는다() {
        List<PlannedOrder> all = vrLadder("100.00");

        List<Order> existing = TradingOrderSlots.withCancelledRungs(StrategyType.VR, placed(all.subList(0, 1)), () -> placed(all.subList(1, all.size())));

        assertThat(TradingOrderSlots.creatable(vr, all, existing, vrPosition)).isEmpty();
    }

    @Test
    void 무한매수는_취소한_주문을_전처럼_보충한다() {
        List<Order> open = placed(infiniteBuys("100.00"));

        assertThat(TradingOrderSlots.withCancelledRungs(StrategyType.INFINITE, open, () -> { throw new AssertionError("조회하지 않는다"); })).isSameAs(open);
    }

    @Test
    void VR_개장_사다리_수량은_마감_첫_매수를_줄이지_않는다() {
        PlannedOrder bootstrap = PlannedOrder.of(TODAY, StrategyTicker.TQQQ, OrderType.LOC, OrderDirection.BUY, 3,
                new BigDecimal("50.00"), OrderTiming.AT_CLOSE, "VR_BUY_01");

        assertThat(TradingOrderSlots.creatable(vr, List.of(bootstrap), placed(vrLadder("100.00")), vrPosition)).containsExactly(bootstrap);
    }

    // 1차·재실행 후보 — 계획 때와 같이 캡을 적용한다(캡이 모든 매수가보다 높으면 원본 그대로)
    private List<PlannedOrder> infiniteBuys(String cap) {
        return capped(infinite, buys(new InfiniteStrategy().buildOrders(early, TODAY)), cap, StrategyTicker.SOXL);
    }

    private List<PlannedOrder> vrLadder(String cap) {
        return capped(vr, buys(new VrStrategy().buildOrders(vrPosition, StrategyTicker.TQQQ, new BigDecimal("50.00"), TODAY)), cap, StrategyTicker.TQQQ);
    }

    private List<PlannedOrder> capped(CycleOrderStrategy<?> strategy, List<PlannedOrder> buys, String cap, StrategyTicker ticker) {
        BigDecimal capPrice = new BigDecimal(cap);
        if (buys.stream().noneMatch(o -> o.price().compareTo(capPrice) > 0)) return buys;
        return strategy.capBuyOrders(buys, capPrice, strategy == vr ? vrPosition : early, ticker, TODAY);
    }

    private static List<PlannedOrder> buys(List<PlannedOrder> orders) {
        return orders.stream().filter(o -> o.direction() == OrderDirection.BUY).toList();
    }

    private static List<Order> placed(List<PlannedOrder> orders) {
        return orders.stream().map(o -> anOrder().tradeDate(TODAY).ticker(o.ticker()).orderType(o.orderType()).timing(o.timing())
                .direction(o.direction()).quantity(BigDecimal.valueOf(o.quantity())).price(o.price()).orderLeg(o.orderLeg())
                .status(OrderStatus.PLACED).build()).toList();
    }

    private static List<String> legs(List<PlannedOrder> orders) {
        return orders.stream().map(PlannedOrder::orderLeg).toList();
    }

    private static int quantity(List<PlannedOrder> orders) {
        return orders.stream().mapToInt(PlannedOrder::quantity).sum();
    }
}
