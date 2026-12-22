package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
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
import java.util.stream.Stream;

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

        assertThat(TradingOrderSlots.excludeExisting(infinite, rerun, placed(first))).isEmpty();
    }

    @Test
    void 무한매수_평단_별지점_매수가_모두_접수됐으면_병합_매수를_다시_만들지_않는다() {
        assertThat(TradingOrderSlots.excludeExisting(infinite, infiniteBuys("45.00"), placed(infiniteBuys("100.00")))).isEmpty();
    }

    @Test
    void 무한매수_한쪽만_접수됐으면_병합_매수는_남은_금액만큼만_만든다() {
        List<PlannedOrder> avgOnly = infiniteBuys("100.00").stream().filter(o -> o.orderLeg().equals("INFINITE_EARLY_AVG_BUY")).toList();
        List<PlannedOrder> rerun = infiniteBuys("45.00");
        PlannedOrder merged = rerun.stream().filter(o -> o.orderLeg().equals("INFINITE_EARLY_MERGED_BUY")).findFirst().orElseThrow();

        List<PlannedOrder> fresh = TradingOrderSlots.excludeExisting(infinite, rerun, placed(avgOnly));

        PlannedOrder shrunk = fresh.stream().filter(o -> o.orderLeg().equals("INFINITE_EARLY_MERGED_BUY")).findFirst().orElseThrow();
        assertThat(shrunk.quantity()).isPositive().isLessThan(merged.quantity());
        assertThat(AccountBalance.buyTotal(avgOnly).add(AccountBalance.buyTotal(List.of(shrunk))))
                .isLessThanOrEqualTo(AccountBalance.buyTotal(List.of(merged)));
    }

    @Test
    void 무한매수_1회분이_작아도_한쪽만_접수됐으면_나머지_1주는_낸다() {
        // 1회분 $100 — 평단 1주@50 접수 뒤 병합 2주@42로 바뀌면 남은 $34는 1주 값이 안 되지만 최소 1주 규칙을 따른다
        InfinitePosition small = new InfinitePosition(
                new AccountBalance(10, new BigDecimal("50.00"), new BigDecimal("1500")), StrategyTicker.SOXL, new BigDecimal("50.00"), 20);
        List<PlannedOrder> first = buys(new InfiniteStrategy().buildOrders(small, TODAY));
        List<PlannedOrder> avgOnly = first.stream().filter(o -> o.orderLeg().equals("INFINITE_EARLY_AVG_BUY")).toList();
        List<PlannedOrder> rerun = infinite.capBuyOrders(first, new BigDecimal("42.00"), small, null, StrategyTicker.SOXL, TODAY);

        List<PlannedOrder> fresh = TradingOrderSlots.excludeExisting(infinite, rerun, placed(avgOnly));

        assertThat(fresh.stream().filter(o -> o.orderLeg().equals("INFINITE_EARLY_MERGED_BUY")).toList())
                .singleElement().extracting(PlannedOrder::quantity).isEqualTo(1);
    }

    @Test
    void 무한매수_같은_구성에서_빠진_매수와_보정은_그대로_보충한다() {
        List<PlannedOrder> all = infiniteBuys("100.00");
        List<PlannedOrder> live = all.stream()
                .filter(o -> !o.orderLeg().equals("INFINITE_EARLY_REF_BUY") && !o.orderLeg().equals("INFINITE_CORRECTION_02")).toList();

        assertThat(legs(TradingOrderSlots.excludeExisting(infinite, all, placed(live))))
                .containsExactlyInAnyOrder("INFINITE_EARLY_REF_BUY", "INFINITE_CORRECTION_02");
    }

    @Test
    void 무한매수_매도는_매수_구성이_달라도_보충한다() {
        PlannedOrder sell = PlannedOrder.of(TODAY, StrategyTicker.SOXL, OrderType.LOC, OrderDirection.SELL, 2, new BigDecimal("55.00"), "INFINITE_LOC_SELL");
        List<PlannedOrder> rerun = Stream.concat(infiniteBuys("100.00").stream(), Stream.of(sell)).toList();

        assertThat(TradingOrderSlots.excludeExisting(infinite, rerun, placed(infiniteBuys("45.00")))).containsExactly(sell);
    }

    @Test
    void VR_병합된_사다리가_접수됐으면_가격이_올라_늘어난_단을_다시_사지_않는다() {
        List<PlannedOrder> first = vrLadder("47.00");
        List<PlannedOrder> rerun = vrLadder("100.00");
        assertThat(rerun).hasSizeGreaterThan(first.size()); // 전제 — 병합이 풀려 단 번호가 늘어난다

        assertThat(TradingOrderSlots.excludeExisting(vr, rerun, placed(first))).isEmpty();
    }

    @Test
    void VR_같은_사다리에서_빠진_단은_그대로_보충한다() {
        List<PlannedOrder> all = vrLadder("100.00");
        List<PlannedOrder> live = all.stream().filter(o -> !o.orderLeg().equals("VR_BUY_03")).toList();

        assertThat(legs(TradingOrderSlots.excludeExisting(vr, all, placed(live)))).containsExactly("VR_BUY_03");
    }

    @Test
    void VR_사다리가_바뀐_재실행은_빠진_수량까지만_보충한다() {
        List<PlannedOrder> first = vrLadder("47.00");
        List<PlannedOrder> live = first.stream().filter(o -> !o.orderLeg().equals("VR_BUY_03")).toList(); // 1주 거절됨

        List<PlannedOrder> fresh = TradingOrderSlots.excludeExisting(vr, vrLadder("100.00"), placed(live));

        assertThat(quantity(fresh)).isEqualTo(1);
        assertThat(quantity(live) + quantity(fresh)).isEqualTo(quantity(first));
    }

    @Test
    void VR_개장_사다리_수량은_마감_첫_매수를_줄이지_않는다() {
        PlannedOrder bootstrap = PlannedOrder.of(TODAY, StrategyTicker.TQQQ, OrderType.LOC, OrderDirection.BUY, 3,
                new BigDecimal("50.00"), OrderTiming.AT_CLOSE, "VR_BUY_01");

        assertThat(TradingOrderSlots.excludeExisting(vr, List.of(bootstrap), placed(vrLadder("100.00")))).containsExactly(bootstrap);
    }

    // 1차·재실행 후보 — 계획 때와 같이 캡을 적용한다(캡이 모든 매수가보다 높으면 원본 그대로)
    private List<PlannedOrder> infiniteBuys(String cap) {
        return capped(infinite, buys(new InfiniteStrategy().buildOrders(early, TODAY)), cap, StrategyTicker.SOXL);
    }

    private List<PlannedOrder> vrLadder(String cap) {
        return capped(vr, buys(new VrStrategy().buildOrders(vrPosition, StrategyTicker.TQQQ, new BigDecimal("50.00"), TODAY)), cap, StrategyTicker.TQQQ);
    }

    private List<PlannedOrder> capped(CycleOrderStrategy strategy, List<PlannedOrder> buys, String cap, StrategyTicker ticker) {
        BigDecimal capPrice = new BigDecimal(cap);
        if (buys.stream().noneMatch(o -> o.price().compareTo(capPrice) > 0)) return buys;
        return strategy.capBuyOrders(buys, capPrice, early, vrPosition, ticker, TODAY);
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
