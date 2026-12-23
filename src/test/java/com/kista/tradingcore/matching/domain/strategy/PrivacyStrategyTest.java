package com.kista.tradingcore.matching.domain.strategy;

import com.kista.tradingcore.matching.domain.strategy.PrivacyStrategy;

import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.tradingcore.matching.domain.model.PrivacyPlan;
import com.kista.tradingcore.matching.domain.model.PrivacyPlan.PrivacyPlannedTrade;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.shared.kernel.StrategyTicker;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static com.kista.shared.kernel.OrderDirection.BUY;
import static com.kista.shared.kernel.OrderDirection.SELL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("PrivacyStrategy.buildOrders — 보유 잔량 기준 BUY 가감 / SELL null 잔량 처리")
class PrivacyStrategyTest {

    private static final PrivacyStrategy strategy = new PrivacyStrategy();
    private static final BigDecimal BASE_CYCLE_START = new BigDecimal("1000"); // 기준 사이클 시작가
    private static final BigDecimal INITIAL_USD_DEPOSIT = new BigDecimal("1000"); // 우리 자산 1000 — 1배수: 1000/1000=1.00
    private static final BigDecimal PRICE = BigDecimal.ONE; // 평가가 — FIDA 평단과 같아 FIDA 자산은 항상 currentCycleStart
    private static final LocalDate DATE = LocalDate.of(2026, 5, 26);
    private static final StrategyTicker TICKER = StrategyTicker.SOXL;

    // 계좌잔고 헬퍼 — 우리 자산(예수금 + 보유 × PRICE)이 ourAsset이 되도록 예수금을 역산
    private static AccountBalance balance(int holdings, BigDecimal ourAsset) {
        return new AccountBalance(holdings, new BigDecimal("30.00"), ourAsset.subtract(BigDecimal.valueOf(holdings).multiply(PRICE)));
    }

    // 기준 매매표 헬퍼 — 평단=PRICE, 실현손익 0, currentCycleStart=1000 → FIDA 자산 1000 (우리 자산/1000 = 배수)
    private static PrivacyPlan base(int holdings, List<PrivacyPlannedTrade> trades) {
        return new PrivacyPlan(holdings, PRICE, BigDecimal.ZERO, BASE_CYCLE_START, trades);
    }

    private static PrivacyPlannedTrade buy(int quantity, String price) {
        return new PrivacyPlannedTrade(DATE, TICKER, OrderType.LIMIT, OrderDirection.BUY, quantity, new BigDecimal(price));
    }

    private static PrivacyPlannedTrade sell(int quantity, String price) {
        return new PrivacyPlannedTrade(DATE, TICKER, OrderType.LIMIT, OrderDirection.SELL, quantity, new BigDecimal(price));
    }

    private static PrivacyPlannedTrade sellNull(String price) {
        return new PrivacyPlannedTrade(DATE, TICKER, OrderType.LIMIT, OrderDirection.SELL, null, new BigDecimal(price));
    }

    @Test
    @DisplayName("정확 일치 — diff=0 이면 BUY/SELL 모두 multiple 적용 그대로 반환")
    void exactMatch() {
        // 기준표 holdings=240, balance=240 → diff=0
        PrivacyPlan base = base(240, List.of(buy(100, "10"), buy(80, "9"), sell(50, "12")));
        List<PlannedOrder> orders = strategy.buildOrders(balance(240, INITIAL_USD_DEPOSIT), PRICE, base);

        assertThat(orders).hasSize(3);
        assertThat(buyOrders(orders)).extracting(PlannedOrder::quantity).containsExactlyInAnyOrder(100, 80);
        assertThat(sellOrders(orders)).extracting(PlannedOrder::quantity).containsExactly(50);
        assertThat(buyOrders(orders)).extracting(PlannedOrder::orderLeg)
                .containsExactly("PRIVACY_BUY_01", "PRIVACY_BUY_02");
        assertThat(sellOrders(orders)).extracting(PlannedOrder::orderLeg)
                .containsExactly("PRIVACY_SELL_01");
    }

    @Test
    @DisplayName("FIDA LIMIT 기준표 주문은 BUY·SELL(명시·잔량 전부) 모두 LIMIT_VWAP으로 변환한다")
    void convertsLimitToLimitVwap() {
        PrivacyPlan base = base(240, List.of(buy(100, "10"), sell(50, "12"), sellNull("13")));
        List<PlannedOrder> orders = strategy.buildOrders(balance(240, INITIAL_USD_DEPOSIT), PRICE, base);

        assertThat(orders).isNotEmpty().allMatch(o -> o.orderType() == OrderType.LIMIT_VWAP);
        assertThat(buyOrders(orders)).hasSize(1);
        assertThat(sellOrders(orders)).hasSize(2);
    }

    @Test
    @DisplayName("입력 순서가 달라도 가격 정렬 기준으로 같은 leg를 부여")
    void assignsStableLegsAfterSorting() {
        PrivacyPlan base = base(240, List.of(
                sell(20, "13"),
                buy(80, "9"),
                sell(10, "12"),
                buy(100, "10")
        ));

        List<PlannedOrder> orders = strategy.buildOrders(balance(240, INITIAL_USD_DEPOSIT), PRICE, base);

        assertThat(buyOrders(orders)).extracting(PlannedOrder::price, PlannedOrder::orderLeg)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(new BigDecimal("10"), "PRIVACY_BUY_01"),
                        org.assertj.core.groups.Tuple.tuple(new BigDecimal("9"), "PRIVACY_BUY_02"));
        assertThat(sellOrders(orders)).extracting(PlannedOrder::price, PlannedOrder::orderLeg)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(new BigDecimal("12"), "PRIVACY_SELL_01"),
                        org.assertj.core.groups.Tuple.tuple(new BigDecimal("13"), "PRIVACY_SELL_02"));
    }

    @Test
    @DisplayName("증액 — 보유 부족 시 가장 싼 BUY에 부족분 전량 추가")
    void increaseOnShortfall() {
        // target=240, current=200, diff=+40 → 가장 싼 8$ BUY(60→100주)
        PrivacyPlan base = base(240, List.of(buy(100, "10"), buy(80, "9"), buy(60, "8"), sell(50, "12")));
        List<PlannedOrder> orders = strategy.buildOrders(balance(200, INITIAL_USD_DEPOSIT), PRICE, base);

        assertThat(buyOrders(orders)).hasSize(3);
        PlannedOrder cheapestBuy = buyOrders(orders).stream()
                .filter(o -> o.price().compareTo(new BigDecimal("8")) == 0)
                .findFirst().orElseThrow();
        assertThat(cheapestBuy.quantity()).isEqualTo(100); // 60 + 40
        // 나머지 BUY는 그대로
        assertThat(buyOrders(orders)).extracting(PlannedOrder::quantity).contains(100, 80);
        assertThat(sellOrders(orders)).extracting(PlannedOrder::quantity).containsExactly(50);
    }

    @Test
    @DisplayName("감액 단일 차감 — 초과분이 가장 비싼 BUY 1건 내 — 해당 건만 차감")
    void decreasePartialSingleEntry() {
        // target=240, current=270, diff=-30 → 가장 비싼 10$ BUY(100→70주)
        PrivacyPlan base = base(240, List.of(buy(100, "10"), buy(80, "9"), buy(60, "8"), sell(50, "12")));
        List<PlannedOrder> orders = strategy.buildOrders(balance(270, INITIAL_USD_DEPOSIT), PRICE, base);

        PlannedOrder mostExpensiveBuy = buyOrders(orders).stream()
                .filter(o -> o.price().compareTo(new BigDecimal("10")) == 0)
                .findFirst().orElseThrow();
        assertThat(mostExpensiveBuy.quantity()).isEqualTo(70); // 100 - 30
        assertThat(buyOrders(orders)).extracting(PlannedOrder::quantity).contains(80, 60);
    }

    @Test
    @DisplayName("감액 이월 — 초과분 > 가장 비싼 BUY → 제거 후 다음 비싼 BUY로 이월 차감")
    void decreaseWithCarryover() {
        // target=240, current=370, diff=-130
        // 10$BUY(100주) 전량 차감 후 remaining=30 → 9$BUY(80→50주)
        PrivacyPlan base = base(240, List.of(buy(100, "10"), buy(80, "9"), buy(60, "8"), sell(50, "12")));
        List<PlannedOrder> orders = strategy.buildOrders(balance(370, INITIAL_USD_DEPOSIT), PRICE, base);

        // 10$BUY는 quantity=0이므로 결과에서 제외
        assertThat(buyOrders(orders)).noneMatch(o -> o.price().compareTo(new BigDecimal("10")) == 0);
        PlannedOrder secondBuy = buyOrders(orders).stream()
                .filter(o -> o.price().compareTo(new BigDecimal("9")) == 0)
                .findFirst().orElseThrow();
        assertThat(secondBuy.quantity()).isEqualTo(50); // 80 - 30
        assertThat(buyOrders(orders)).extracting(PlannedOrder::quantity).contains(60); // 8$는 그대로
    }

    @Test
    @DisplayName("감액 BUY 모두 소진 — 초과분 > BUY 합 → BUY 전부 제거, SELL만 반환")
    void decreaseExceedsAllBuys() {
        // target=0, current=250 → diff=-250, BUY 합=240 → 모두 0 후 잔여 10 무시
        PrivacyPlan base = base(0, List.of(buy(100, "10"), buy(80, "9"), buy(60, "8"), sell(50, "12")));
        List<PlannedOrder> orders = strategy.buildOrders(balance(250, INITIAL_USD_DEPOSIT), PRICE, base);

        assertThat(buyOrders(orders)).isEmpty();
        assertThat(sellOrders(orders)).hasSize(1);
    }

    @Test
    @DisplayName("BUY 0개 케이스 — SELL만 있을 때 diff 무관하게 SELL만 반환")
    void noBuyTrades() {
        // diff != 0 이지만 BUY 후보 없음
        PrivacyPlan base = base(240, List.of(sell(50, "12"), sell(30, "13")));
        List<PlannedOrder> orders = strategy.buildOrders(balance(100, INITIAL_USD_DEPOSIT), PRICE, base);

        assertThat(buyOrders(orders)).isEmpty();
        assertThat(sellOrders(orders)).hasSize(2);
    }

    @Test
    @DisplayName("quantity null trade — 필터링되어 결과에 미포함")
    void nullQuantityFiltered() {
        PrivacyPlannedTrade nullQuantity = new PrivacyPlannedTrade(DATE, TICKER, OrderType.LOC, OrderDirection.BUY, null, new BigDecimal("10"));
        PrivacyPlan base = base(100, List.of(nullQuantity, buy(80, "9"), sell(50, "12")));
        List<PlannedOrder> orders = strategy.buildOrders(balance(100, INITIAL_USD_DEPOSIT), PRICE, base);

        // null quantity BUY는 제외, 유효한 BUY(9$)와 SELL(12$)만 포함
        assertThat(orders).hasSize(2);
        assertThat(buyOrders(orders)).hasSize(1);
        assertThat(buyOrders(orders).getFirst().price()).isEqualTo(new BigDecimal("9"));
    }

    // ── 소수점 배수 수량 계산 ───────────────────────────────────────────────

    @Test
    @DisplayName("배수 0.5 — totalFraction=1.0 → 작은 매수에 보너스 +1")
    void multipleHalfFloorOnlyAtOrderCreation() {
        // BUY: $298.8×3, $279.02×3, multiple=0.5
        // 실수 수량: 1.5, 1.5 → floor: 1, 1 → fraction: 0.5, 0.5 → totalFraction=1.0 → bonus=1
        // 작은 매수(279.02$): 1.5 + 1 = 2.5 → floor=2
        BigDecimal initialDeposit = new BigDecimal("500"); // 500/1000 = 0.50
        PrivacyPlan base = base(6, List.of(
                buy(3, "298.8"),
                buy(3, "279.02")
        ));
        List<PlannedOrder> orders = strategy.buildOrders(balance(3, initialDeposit), PRICE, base);

        List<PlannedOrder> buys = buyOrders(orders);
        assertThat(buys).hasSize(2);
        PlannedOrder highBuy = buys.stream().filter(o -> o.price().compareTo(new BigDecimal("298.8")) == 0).findFirst().orElseThrow();
        PlannedOrder lowBuy  = buys.stream().filter(o -> o.price().compareTo(new BigDecimal("279.02")) == 0).findFirst().orElseThrow();
        assertThat(highBuy.quantity()).isEqualTo(1);
        assertThat(lowBuy.quantity()).isEqualTo(2); // 버림 보정 +1
    }

    @Test
    @DisplayName("BUY 3개 — totalFraction≥2 → 작은 매수에 보너스 +2")
    void fractionBonusTwoWithThreeBuys() {
        // BUY: $10×7, $9×7, $8×7, multiple=0.99
        // 실수: 6.93, 6.93, 6.93 → floor: 6, 6, 6 → fraction: 0.93×3=2.79 → bonus=2
        // 작은 매수(8$): 6.93+2=8.93 → floor=8
        BigDecimal initialDeposit = new BigDecimal("990"); // 990/1000 = 0.99
        PrivacyPlan base = base(21, List.of(buy(7, "10"), buy(7, "9"), buy(7, "8")));
        List<PlannedOrder> orders = strategy.buildOrders(balance(21, initialDeposit), PRICE, base);

        List<PlannedOrder> buys = buyOrders(orders);
        assertThat(buys).hasSize(3);
        PlannedOrder smallestBuy = buys.stream().filter(o -> o.price().compareTo(new BigDecimal("8")) == 0).findFirst().orElseThrow();
        assertThat(smallestBuy.quantity()).isEqualTo(8); // 6 + bonus 2
        assertThat(buys.stream().filter(o -> o.price().compareTo(new BigDecimal("10")) == 0).findFirst().orElseThrow().quantity()).isEqualTo(6);
        assertThat(buys.stream().filter(o -> o.price().compareTo(new BigDecimal("9")) == 0).findFirst().orElseThrow().quantity()).isEqualTo(6);
    }

    @Test
    @DisplayName("totalFraction<1 — bonus=0 → 버림 보정 없음")
    void fractionBonusZeroWhenFractionLessThanOne() {
        // BUY: $10×5, $9×3, multiple=1.1
        // 실수: 5.5, 3.3 → fraction: 0.5+0.3=0.8 → bonus=0 → floor: 5, 3 그대로
        // diff=0: base.holdings(10) × 1.1 = 11 = balance(11)
        BigDecimal initialDeposit = new BigDecimal("1100"); // 1100/1000 = 1.10
        PrivacyPlan base = base(10, List.of(buy(5, "10"), buy(3, "9")));
        List<PlannedOrder> orders = strategy.buildOrders(balance(11, initialDeposit), PRICE, base);

        List<PlannedOrder> buys = buyOrders(orders);
        assertThat(buys).hasSize(2);
        assertThat(buys.stream().filter(o -> o.price().compareTo(new BigDecimal("10")) == 0).findFirst().orElseThrow().quantity()).isEqualTo(5);
        assertThat(buys.stream().filter(o -> o.price().compareTo(new BigDecimal("9")) == 0).findFirst().orElseThrow().quantity()).isEqualTo(3);
    }

    @Test
    @DisplayName("배수 0.3 — 실수 수량 0.3, diff 보정 후에도 floor 결과 0 → BUY 없음")
    void multipleSmallFloorResultsInZero() {
        // BUY: $500×1, multiple=0.3 → 실수 수량 0.3
        // target=0.3, balance=0 → diff=+0.3 → 0.3+0.3=0.6 → floor=0 → BUY 없음
        BigDecimal initialDeposit = new BigDecimal("300"); // 300/1000 = 0.30
        PrivacyPlan base = base(1, List.of(buy(1, "500")));
        List<PlannedOrder> orders = strategy.buildOrders(balance(0, initialDeposit), PRICE, base);

        assertThat(buyOrders(orders)).isEmpty();
    }

    @Test
    @DisplayName("배수가 정수이면 수량 손실 없음")
    void noRemainingBudgetWhenMultipleIsExact() {
        // BUY: $10×100, $9×80, multiple=1.00 → 수량 그대로
        PrivacyPlan base = base(240, List.of(buy(100, "10"), buy(80, "9"), sell(50, "12")));
        List<PlannedOrder> orders = strategy.buildOrders(balance(240, INITIAL_USD_DEPOSIT), PRICE, base);

        assertThat(buyOrders(orders)).extracting(PlannedOrder::quantity).containsExactlyInAnyOrder(100, 80);
    }

    @Test
    @DisplayName("multiple 적용 — 우리 자산 1500 ÷ FIDA 자산 1000 = 1.5 → BUY/SELL 수량 1.5배 반영 (소수점 버림)")
    void multipleApplied() {
        // 우리 자산 1500 ÷ FIDA 자산 1000(평단=평가가라 currentCycleStart) → multiple=1.50
        // 100주→150주, 80주→120주, sell 50주→75주
        BigDecimal initialDeposit = new BigDecimal("1500"); // 1500/1000 = 1.50
        PrivacyPlan base = base(200, List.of(buy(100, "10"), buy(80, "9"), sell(50, "12")));
        // balance=300(=200*1.5), target=300 → diff=0
        List<PlannedOrder> orders = strategy.buildOrders(balance(300, initialDeposit), PRICE, base);

        assertThat(buyOrders(orders)).extracting(PlannedOrder::quantity).containsExactlyInAnyOrder(150, 120);
        assertThat(sellOrders(orders)).extracting(PlannedOrder::quantity).containsExactly(75);
    }

    // ── SELL 버림 결과 quantity=0 필터 ───────────────────────────────────────

    @Test
    @DisplayName("SELL 버림 후 quantity=0 — 버림 보정 미적용 항목은 결과에서 제외 (BUY qty>0 필터와 대칭)")
    void zeroQuantitySellExcludedAfterFloor() {
        // multiple=0.10 — 8/10/9주 → floor 0/1/0 → 버림 보정 bonus=1(가장 비싼 113.94에 가산) → 최종 0/1/1
        // quantity=0(98.30)은 제외되고 나머지 2건만 반환
        BigDecimal initialDeposit = new BigDecimal("100"); // 100/1000 = 0.10
        PrivacyPlan base = base(0, List.of(
                sell(8, "98.30"), sell(10, "101.39"), sell(9, "113.94")));
        List<PlannedOrder> orders = strategy.buildOrders(balance(91, initialDeposit), PRICE, base);

        assertThat(sellOrders(orders)).hasSize(2);
        assertThat(sellOrders(orders)).extracting(PlannedOrder::price, PlannedOrder::quantity)
                .containsExactlyInAnyOrder(
                        org.assertj.core.groups.Tuple.tuple(new BigDecimal("101.39"), 1),
                        org.assertj.core.groups.Tuple.tuple(new BigDecimal("113.94"), 1));
    }

    @Test
    @DisplayName("SELL 버림 후 quantity=0 — 버림 보정도 없는 단건은 결과에서 완전히 제외")
    void zeroQuantitySellExcludedWithoutBonus() {
        // multiple=0.20 — 3주 → 0.6 → floor=0, totalFraction=0.6<1 → bonus=0 → 결과 없음
        BigDecimal initialDeposit = new BigDecimal("200"); // 200/1000 = 0.20
        PrivacyPlan base = base(0, List.of(sell(3, "10")));
        List<PlannedOrder> orders = strategy.buildOrders(balance(0, initialDeposit), PRICE, base);

        assertThat(sellOrders(orders)).isEmpty();
    }

    // ── SELL null quantity = "잔량 전부 매도" ───────────────────────────────

    @Test
    @DisplayName("null SELL + 명시 SELL 다수 — 잔량에서 명시 SELL 합 차감 후 null SELL 수량 결정")
    void nullSellWithMultipleExplicit() {
        // balance=70, SELL A=23, B=22, C=null → C = 70 - 23 - 22 = 25
        PrivacyPlan base = base(100, List.of(sell(23, "12"), sell(22, "13"), sellNull("14")));
        List<PlannedOrder> orders = strategy.buildOrders(balance(70, INITIAL_USD_DEPOSIT), PRICE, base);

        assertThat(sellOrders(orders)).hasSize(3);
        assertThat(sellOrders(orders)).extracting(PlannedOrder::quantity).containsExactlyInAnyOrder(23, 22, 25);
        assertThat(orders).extracting(PlannedOrder::orderLeg)
                .containsExactly("PRIVACY_SELL_01", "PRIVACY_SELL_02", "PRIVACY_SELL_03");
    }

    @Test
    @DisplayName("null SELL + 명시 SELL 1건 — 잔량에서 명시 SELL 차감")
    void nullSellWithOneExplicit() {
        // balance=50, SELL A=null, B=12 → A = 50 - 12 = 38
        PrivacyPlan base = base(100, List.of(sellNull("13"), sell(12, "14")));
        List<PlannedOrder> orders = strategy.buildOrders(balance(50, INITIAL_USD_DEPOSIT), PRICE, base);

        assertThat(sellOrders(orders)).hasSize(2);
        assertThat(sellOrders(orders)).extracting(PlannedOrder::quantity).containsExactlyInAnyOrder(38, 12);
    }

    @Test
    @DisplayName("null SELL만 있음 — 잔량 전체가 null SELL 수량")
    void nullSellOnly() {
        // balance=100, SELL [null] → remaining = 100
        PrivacyPlan base = base(100, List.of(sellNull("12")));
        List<PlannedOrder> orders = strategy.buildOrders(balance(100, INITIAL_USD_DEPOSIT), PRICE, base);

        assertThat(sellOrders(orders)).hasSize(1);
        assertThat(sellOrders(orders).getFirst().quantity()).isEqualTo(100);
    }

    @Test
    @DisplayName("명시 SELL 합 = balance — null SELL remaining=0 → null SELL 제외")
    void nullSellExcludedWhenRemainingZero() {
        // balance=50, SELL [50, null] → remaining=0 → null SELL 제외
        PrivacyPlan base = base(100, List.of(sell(50, "12"), sellNull("13")));
        List<PlannedOrder> orders = strategy.buildOrders(balance(50, INITIAL_USD_DEPOSIT), PRICE, base);

        assertThat(sellOrders(orders)).hasSize(1);
        assertThat(sellOrders(orders).getFirst().quantity()).isEqualTo(50);
    }

    @Test
    @DisplayName("명시 SELL 합 > balance — 명시 SELL 자체가 보유수량으로 캡되고 null SELL은 제외")
    void nullSellExcludedWhenRemainingNegative() {
        // balance=50, SELL [70, null] → 명시 SELL 70이 보유수량 50으로 캡 → remaining=0 → null SELL 제외
        PrivacyPlan base = base(100, List.of(sell(70, "12"), sellNull("13")));
        List<PlannedOrder> orders = strategy.buildOrders(balance(50, INITIAL_USD_DEPOSIT), PRICE, base);

        assertThat(sellOrders(orders)).hasSize(1);
        assertThat(sellOrders(orders).getFirst().quantity()).isEqualTo(50);
    }

    @Test
    @DisplayName("null SELL 2개 — IllegalStateException 발생")
    void nullSellTwiceThrows() {
        PrivacyPlan base = base(100, List.of(sellNull("12"), sellNull("13")));
        assertThatThrownBy(() -> strategy.buildOrders(balance(100, INITIAL_USD_DEPOSIT), PRICE, base))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("수량이 없는 매도 주문은 1개만 허용");
    }

    @Test
    @DisplayName("multiple 적용 — null SELL은 절대 잔량 기준, 명시 SELL은 multiple 적용")
    void nullSellMultipleApplied() {
        // 우리 자산 1500 ÷ FIDA 자산 1000(평단=평가가라 currentCycleStart) → multiple=1.50
        // 명시 SELL: 10 × 1.5 = 15, null SELL: 30 - 15 = 15
        BigDecimal initialDeposit = new BigDecimal("1500");
        PrivacyPlan base = base(100, List.of(sell(10, "12"), sellNull("13")));
        List<PlannedOrder> orders = strategy.buildOrders(balance(30, initialDeposit), PRICE, base);

        assertThat(sellOrders(orders)).hasSize(2);
        assertThat(sellOrders(orders)).extracting(PlannedOrder::quantity).containsExactlyInAnyOrder(15, 15);
    }

    // ── SELL 합계가 보유수량 초과 시 캡 (가장 싼 SELL부터 차감) ──────────────

    @Test
    @DisplayName("SELL 캡 단일 차감 — 초과분이 가장 싼 SELL 1건 내 — 해당 건만 차감")
    void sellCapPartialSingleEntry() {
        // SELL 합=155.28×7 + 157.52×7 + 164.38×6=20, holdings=17 → excess=3 → 가장 싼 155.28에서 3주 차감
        PrivacyPlan base = base(0, List.of(
                sell(7, "155.28"), sell(7, "157.52"), sell(6, "164.38")));
        List<PlannedOrder> orders = strategy.buildOrders(balance(17, INITIAL_USD_DEPOSIT), PRICE, base);

        assertThat(sellOrders(orders)).hasSize(3);
        PlannedOrder cheapestSell = sellOrders(orders).stream()
                .filter(o -> o.price().compareTo(new BigDecimal("155.28")) == 0)
                .findFirst().orElseThrow();
        assertThat(cheapestSell.quantity()).isEqualTo(4); // 7 - 3
        assertThat(sellOrders(orders)).extracting(PlannedOrder::quantity).contains(7, 6); // 나머지는 그대로
    }

    @Test
    @DisplayName("SELL 캡 이월 — 초과분 > 가장 싼 SELL → 제거 후 다음 싼 SELL로 이월 차감")
    void sellCapCarryover() {
        // SELL 합=7+7+6=20, holdings=5 → excess=15
        // 155.28(7) 전량 차감 후 remaining=8 → 157.52(7) 전량 차감 후 remaining=1 → 164.38(6→5)
        PrivacyPlan base = base(0, List.of(
                sell(7, "155.28"), sell(7, "157.52"), sell(6, "164.38")));
        List<PlannedOrder> orders = strategy.buildOrders(balance(5, INITIAL_USD_DEPOSIT), PRICE, base);

        // 가장 싼 두 SELL은 quantity=0이 되어 결과에서 제외
        assertThat(sellOrders(orders)).noneMatch(o -> o.price().compareTo(new BigDecimal("155.28")) == 0);
        assertThat(sellOrders(orders)).noneMatch(o -> o.price().compareTo(new BigDecimal("157.52")) == 0);
        PlannedOrder mostExpensiveSell = sellOrders(orders).stream()
                .filter(o -> o.price().compareTo(new BigDecimal("164.38")) == 0)
                .findFirst().orElseThrow();
        assertThat(mostExpensiveSell.quantity()).isEqualTo(5); // 6 - 1
    }

    @Test
    @DisplayName("SELL 캡 전량 소진 — 초과분 > SELL 합 → SELL 전부 제거")
    void sellCapExceedsAllSells() {
        // SELL 합=7+7=14, holdings=0 → excess=14 → 전부 제거
        PrivacyPlan base = base(0, List.of(sell(7, "155.28"), sell(7, "157.52")));
        List<PlannedOrder> orders = strategy.buildOrders(balance(0, INITIAL_USD_DEPOSIT), PRICE, base);

        assertThat(sellOrders(orders)).isEmpty();
    }

    @Test
    @DisplayName("SELL 캡 이월 + null SELL 병존 — 캡으로 줄어든 명시 SELL 합 기준으로 null SELL remaining 계산")
    void sellCapCarryoverWithNullSellTemplate() {
        // 명시 SELL 합=7+7+6=20, holdings=5 → 캡 후 명시 SELL 합=5(155.28/157.52 제거, 164.38→5)
        // null SELL remaining = holdings(5) - capped 명시 SELL 합(5) = 0 → null SELL 제외
        PrivacyPlan base = base(0, List.of(
                sell(7, "155.28"), sell(7, "157.52"), sell(6, "164.38"), sellNull("170.00")));
        List<PlannedOrder> orders = strategy.buildOrders(balance(5, INITIAL_USD_DEPOSIT), PRICE, base);

        assertThat(sellOrders(orders)).hasSize(1);
        PlannedOrder remaining = sellOrders(orders).getFirst();
        assertThat(remaining.price()).isEqualByComparingTo("164.38");
        assertThat(remaining.quantity()).isEqualTo(5); // 6 - 1(이월 차감), null SELL은 remaining=0으로 제외
    }

    @Test
    @DisplayName("SELL 합 = 보유수량 — 정확히 일치하면 캡 없이 그대로 반환")
    void sellCapNotAppliedWhenExactlyEqualToHoldings() {
        PrivacyPlan base = base(0, List.of(sell(7, "155.28"), sell(7, "157.52"), sell(6, "164.38")));
        List<PlannedOrder> orders = strategy.buildOrders(balance(20, INITIAL_USD_DEPOSIT), PRICE, base);

        assertThat(sellOrders(orders)).extracting(PlannedOrder::quantity).containsExactlyInAnyOrder(7, 7, 6);
    }

    @Test
    @DisplayName("FIDA가 수량을 적어 전량 매도해도 초과 보유분은 팔지 않고, 다음 날 BUY에서 뺀다")
    void explicitFullExitKeepsExcessAndNextBuyAbsorbsIt() {
        PrivacyPlan exit = base(100, List.of(sell(60, "12"), sell(40, "13")));
        PrivacyPlan nextDay = base(0, List.of(buy(5, "10")));

        List<PlannedOrder> exitOrders = strategy.buildOrders(balance(103, INITIAL_USD_DEPOSIT), PRICE, exit);
        List<PlannedOrder> nextOrders = strategy.buildOrders(balance(3, INITIAL_USD_DEPOSIT), PRICE, nextDay);

        assertThat(sellOrders(exitOrders)).extracting(PlannedOrder::quantity).containsExactly(60, 40);
        assertThat(sellOrders(nextOrders)).isEmpty();
        assertThat(buyOrders(nextOrders)).extracting(PlannedOrder::quantity).containsExactly(2);
    }

    // ── 자산비 배수 산출 ────────────────────────────────────────────────────

    @Test
    @DisplayName("운영 2026-11-11 사례 — 자산비 배수 4.86, BUY 55.14 → 45주")
    void 운영_2026_11_11_사례_자산비_배수_4_86_BUY_45() {
        AccountBalance balance = new AccountBalance(new BigDecimal("552"), new BigDecimal("50.00"), new BigDecimal("2791.71"));
        PrivacyPlan plan = new PrivacyPlan(112, new BigDecimal("102.09"), new BigDecimal("-2339.37"), new BigDecimal("14434.58"),
                List.of(buy(11, "55.14"), sell(6, "57.90"), sell(6, "65.43"), sell(11, "76.96")));

        assertThat(PrivacyStrategy.multiple(balance, new BigDecimal("56.20"), plan)).isEqualByComparingTo("4.86");
        List<PlannedOrder> orders = strategy.buildOrders(balance, new BigDecimal("56.20"), plan);
        assertThat(buyOrders(orders).stream().filter(o -> o.price().compareTo(new BigDecimal("55.14")) == 0)
                .findFirst().orElseThrow().quantity()).isEqualTo(45);
    }

    @Test
    @DisplayName("FIDA 자산 0 이하 — 예외")
    void FIDA_자산_0이하면_예외() {
        PrivacyPlan plan = new PrivacyPlan(0, null, new BigDecimal("-100"), new BigDecimal("100"), List.of());
        assertThatThrownBy(() -> PrivacyStrategy.multiple(new AccountBalance(0, null, new BigDecimal("1000")), PRICE, plan))
                .isInstanceOf(PrivacyValuationException.class);
    }

    @Test
    @DisplayName("FIDA 보유 있는데 평단 없음 — 예외")
    void FIDA_보유있는데_평단없으면_예외() {
        PrivacyPlan plan = new PrivacyPlan(5, null, BigDecimal.ZERO, BASE_CYCLE_START, List.of());
        assertThatThrownBy(() -> PrivacyStrategy.multiple(new AccountBalance(0, null, new BigDecimal("1000")), PRICE, plan))
                .isInstanceOf(PrivacyValuationException.class);
    }

    @Test
    @DisplayName("FIDA 보유 있고 평가가 null — 예외")
    void FIDA_보유있고_평가가_null이면_예외() {
        PrivacyPlan plan = new PrivacyPlan(5, new BigDecimal("10"), BigDecimal.ZERO, BASE_CYCLE_START, List.of());
        assertThatThrownBy(() -> PrivacyStrategy.multiple(new AccountBalance(0, null, new BigDecimal("1000")), null, plan))
                .isInstanceOf(PrivacyValuationException.class);
    }

    @Test
    @DisplayName("우리 자산 0 이하 — 예외")
    void 우리_자산_0이하면_예외() {
        PrivacyPlan plan = new PrivacyPlan(0, null, BigDecimal.ZERO, BASE_CYCLE_START, List.of());
        assertThatThrownBy(() -> PrivacyStrategy.multiple(new AccountBalance(0, null, BigDecimal.ZERO), PRICE, plan))
                .isInstanceOf(PrivacyValuationException.class);
    }

    @Test
    @DisplayName("보유 있는데 평가가 null — 예외")
    void 보유있는데_평가가_null이면_예외() {
        PrivacyPlan plan = new PrivacyPlan(0, null, BigDecimal.ZERO, BASE_CYCLE_START, List.of());
        assertThatThrownBy(() -> PrivacyStrategy.multiple(new AccountBalance(5, new BigDecimal("10"), new BigDecimal("1000")), null, plan))
                .isInstanceOf(PrivacyValuationException.class);
    }

    @Test
    @DisplayName("FIDA 보유 0·평단 null — 평가가 없어도 정상, 배수 = 우리 자산(예수금) ÷ FIDA 자산(시작 + 실현손익)")
    void FIDA_보유0_평단null_정상() {
        PrivacyPlan plan = new PrivacyPlan(0, null, new BigDecimal("-200"), BASE_CYCLE_START, List.of());
        assertThat(PrivacyStrategy.multiple(new AccountBalance(0, null, new BigDecimal("400")), null, plan))
                .isEqualByComparingTo("0.50"); // 400 ÷ 800
    }

    // 헬퍼
    private static List<PlannedOrder> buyOrders(List<PlannedOrder> orders) {
        return orders.stream().filter(o -> o.direction() == BUY).toList();
    }

    private static List<PlannedOrder> sellOrders(List<PlannedOrder> orders) {
        return orders.stream().filter(o -> o.direction() == SELL).toList();
    }
}
