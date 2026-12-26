package com.kista.tradingcore.matching.domain.strategy;

import com.kista.tradingcore.matching.domain.model.PlanState;

import com.kista.shared.kernel.DcaFrequency;
import com.kista.shared.kernel.DcaIndicator;
import com.kista.shared.kernel.DcaOperator;
import com.kista.shared.kernel.DcaShortfallPolicy;
import com.kista.shared.kernel.DcaSizingType;
import com.kista.shared.kernel.DcaSkipReason;
import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.model.DcaCondition;
import com.kista.tradingcore.matching.domain.model.DcaRule;
import com.kista.tradingcore.matching.domain.model.DcaRuleDecision;
import com.kista.tradingcore.matching.domain.model.DcaSizing;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

// 주식 규칙 판정(decideRule) — 조건 문구·skip 우선순위·기준가·수량 (구 단일 규칙 decide 테스트를 규칙 판정으로 이관)
class DcaCycleOrderStrategyTest {

    private static final LocalDate DAY = LocalDate.of(2026, 10, 14);
    private static final String KEY = "11111111-1111-1111-1111-111111111111";
    private static final AccountBalance SELL_LEDGER = new AccountBalance(1000, new BigDecimal("50"), BigDecimal.ZERO); // SELL 기본 원장 — 판매가능이 상한
    private final DcaCycleOrderStrategy strategy = new DcaCycleOrderStrategy();

    private static DcaRule rule(OrderDirection dir, String amount, OrderType type, DcaCondition... conds) {
        return new DcaRule(KEY, dir, DcaFrequency.DAILY, null, null, type,
                new DcaSizing(DcaSizingType.AMOUNT, new BigDecimal(amount), null), DcaShortfallPolicy.PARTIAL, List.of(conds));
    }

    private DcaRuleDecision decide(DcaRule r, List<BigDecimal> closes, Integer sellable, AccountBalance ledger,
                                   BigDecimal fearGreed, String currentPrice) {
        return strategy.decideRule(new DcaCycleOrderStrategy.DcaRuleInputs(r, Currency.USD, closes, ledger,
                sellable == null ? null : BigDecimal.valueOf(sellable), fearGreed,
                currentPrice == null ? null : new BigDecimal(currentPrice),
                r.direction() == OrderDirection.BUY ? new BigDecimal("999999999999") : null), BigDecimal.ZERO);
    }

    // 주식 BUY 가용 USD를 직접 지정 — 전일 종가 100 단일 봉, 캡가 = PriceCapPolicy.capFor(100)
    private DcaRuleDecision decideBuyWithCash(DcaShortfallPolicy policy, String amount, String cash) {
        DcaRule r = new DcaRule(KEY, OrderDirection.BUY, DcaFrequency.DAILY, null, null, OrderType.MOC,
                new DcaSizing(DcaSizingType.AMOUNT, new BigDecimal(amount), null), policy, List.of());
        return strategy.decideRule(new DcaCycleOrderStrategy.DcaRuleInputs(r, Currency.USD, List.of(new BigDecimal("100")), null,
                null, null, null, new BigDecimal(cash)), BigDecimal.ZERO);
    }

    private static final BigDecimal CAP_100 = PriceCapPolicy.capFor(new BigDecimal("100"));

    @Test
    void 주식_BUY_PARTIAL은_가용_캡가_수량으로_줄인다() { // want 5주, 가용은 캡가 2주분 + 여유
        BigDecimal cash = CAP_100.multiply(BigDecimal.valueOf(2)).add(BigDecimal.ONE);
        DcaRuleDecision d = decideBuyWithCash(DcaShortfallPolicy.PARTIAL, "500", cash.toPlainString());
        DcaRuleDecision.Planned p = (DcaRuleDecision.Planned) d;
        assertThat(p.quantity()).isEqualByComparingTo("2");
        assertThat(p.limitPrice()).isEqualByComparingTo(CAP_100);
    }

    @Test
    void 주식_BUY_REJECT은_가용_부족이면_INSUFFICIENT_BALANCE() {
        DcaRuleDecision d = decideBuyWithCash(DcaShortfallPolicy.REJECT, "500", CAP_100.toPlainString());
        assertThat(((DcaRuleDecision.Skipped) d).reason()).isEqualTo(DcaSkipReason.INSUFFICIENT_BALANCE);
        assertThat(((DcaRuleDecision.Skipped) d).detail()).isEqualTo("필요 $500.00(기준가 기준) > 가용 $105.00");
    }

    @Test
    void 주식_BUY_PARTIAL도_1주_못_사면_INSUFFICIENT_BALANCE() {
        DcaRuleDecision d = decideBuyWithCash(DcaShortfallPolicy.PARTIAL, "500", "1");
        assertThat(((DcaRuleDecision.Skipped) d).reason()).isEqualTo(DcaSkipReason.INSUFFICIENT_BALANCE);
    }

    @Test
    void 주식_BUY_가용_충분하면_그대로_주문() {
        DcaRuleDecision d = decideBuyWithCash(DcaShortfallPolicy.REJECT, "500", "100000");
        assertThat(((DcaRuleDecision.Planned) d).quantity()).isEqualByComparingTo("5");
    }

    // 수량 지키기(2026-12-26) — 회차 1,000, 기준가 100 → 계획 10주, 캡가 105.00
    @ParameterizedTest(name = "{0} 예수금 {1} → {2}주 @{3}")
    @CsvSource({
            "REJECT, 1000, 10, 100.00", "PARTIAL, 1000, 10, 100.00",       // (a) 예수금 = 회차 금액 → 기준가까지 낮춘다
            "REJECT, 1049.99, 10, 104.99", "PARTIAL, 1049.99, 10, 104.99", // (b) 센트 내림
            "REJECT, 1050, 10, 105.00", "PARTIAL, 1050, 10, 105.00",       // (d) 캡가로 충분
            "REJECT, 5000, 10, 105.00", "PARTIAL, 5000, 10, 105.00",
            "PARTIAL, 999, 9, 105.00"                                      // (c) 기준가로도 모자라면 지금 규칙
    })
    void 주식_BUY는_예수금이_모자라면_지정가를_낮춰_수량을_지킨다(DcaShortfallPolicy policy, String cash, int quantity, String limit) {
        DcaRuleDecision.Planned p = (DcaRuleDecision.Planned) decideBuyWithCash(policy, "1000", cash);
        assertThat(p.quantity()).isEqualByComparingTo(BigDecimal.valueOf(quantity));
        assertThat(p.limitPrice()).isEqualByComparingTo(limit);
        assertThat(p.referencePrice()).isEqualByComparingTo("100");
    }

    @Test
    void 주식_BUY_REJECT은_기준가로도_모자라면_건너뛴다() { // (c)
        DcaRuleDecision.Skipped s = (DcaRuleDecision.Skipped) decideBuyWithCash(DcaShortfallPolicy.REJECT, "1000", "999");
        assertThat(s.reason()).isEqualTo(DcaSkipReason.INSUFFICIENT_BALANCE);
        assertThat(s.detail()).isEqualTo("필요 $1,000.00(기준가 기준) > 가용 $999.00");
    }

    @Test
    void 주식_BUY_기준가가_센트_아래_자리면_올린_가격까지만_낮춘다() { // 기준가 100.005 → 9주, 낮출 수 있는 최저 지정가 100.01
        assertThat(decideBuyAt("100.005", "900.09")).isEqualTo(new DcaRuleDecision.Planned(KEY, OrderDirection.BUY,
                new BigDecimal("9"), new BigDecimal("100.005"), new BigDecimal("100.01")));
        // floor(900.08 / 9) = 100.00 < 기준가 — 필요 금액도 센트로 올린 값이라 가용보다 크게 보인다
        assertThat(((DcaRuleDecision.Skipped) decideBuyAt("100.005", "900.08")).detail()).isEqualTo("필요 $900.09(기준가 기준) > 가용 $900.08");
    }

    private DcaRuleDecision decideBuyAt(String prevClose, String cash) {
        DcaRule r = new DcaRule(KEY, OrderDirection.BUY, DcaFrequency.DAILY, null, null, OrderType.MOC,
                new DcaSizing(DcaSizingType.AMOUNT, new BigDecimal("1000"), null), DcaShortfallPolicy.REJECT, List.of());
        return strategy.decideRule(new DcaCycleOrderStrategy.DcaRuleInputs(r, Currency.USD,
                List.of(new BigDecimal(prevClose)), null, null, null, null, new BigDecimal(cash)), BigDecimal.ZERO);
    }

    @ParameterizedTest(name = "규칙 둘(1,000 + 1,000), 예수금 {0} → 각 10주 @{1}")
    @CsvSource({"2000, 100.00", "2050, 102.50", "2099.99, 104.99", "2100, 105.00"})
    void plan은_매수_규칙_여럿이면_공통_지정가로_모두_계획_수량을_낸다(String cash, String limit) { // (e)
        var plan = planTwoBuys("1000", "1000", cash, DcaShortfallPolicy.REJECT);
        assertThat(plan.orders()).extracting(PlannedOrder::quantity).containsExactly(10, 10);
        assertThat(plan.orders()).extracting(PlannedOrder::price).allSatisfy(p -> assertThat(p).isEqualByComparingTo(limit));
        assertThat(plan.skips()).isEmpty();
    }

    @Test
    void plan_공통_지정가는_규칙_금액이_달라도_같다() { // 10주 + 5주, 예수금 1,500 → 15주 @100.00
        var plan = planTwoBuys("1000", "500", "1500", DcaShortfallPolicy.REJECT);
        assertThat(plan.orders()).extracting(PlannedOrder::quantity).containsExactly(10, 5);
        assertThat(plan.orders()).extracting(PlannedOrder::price).allSatisfy(p -> assertThat(p).isEqualByComparingTo("100.00"));
    }

    @Test
    void plan_매수_규칙_여럿이_기준가로도_모자라면_차례로_지금_규칙을_쓴다() { // 예수금 1,999 < 20 × 100 → 앞 10주 @105, 뒤 REJECT
        var plan = planTwoBuys("1000", "1000", "1999", DcaShortfallPolicy.REJECT);
        assertThat(plan.orders()).extracting(PlannedOrder::quantity).containsExactly(10);
        assertThat(plan.orders().getFirst().price()).isEqualByComparingTo("105.00");
        assertThat(plan.skips()).extracting(DcaRuleDecision.Skipped::reason).containsExactly(DcaSkipReason.INSUFFICIENT_BALANCE);
    }

    @Test
    void plan_공통_지정가도_기준가가_센트_아래_자리면_올린_가격까지만_낮춘다() { // 9주 + 9주, 최저 지정가 100.01 → 필요 1,800.18
        var enough = planBuys("100.005", "1800.18", DcaShortfallPolicy.REJECT, OrderType.MOC, OrderType.MOC);
        assertThat(enough.orders()).extracting(PlannedOrder::price).allSatisfy(p -> assertThat(p).isEqualByComparingTo("100.01"));
        assertThat(enough.orders()).extracting(PlannedOrder::quantity).containsExactly(9, 9);
        // 1,800.10은 기준가(100.005 × 18 = 1,800.09)는 넘지만 센트 지정가로는 모자란다 → 차례 판정: 앞 9주 @105.01, 뒤 REJECT
        var lacking = planBuys("100.005", "1800.10", DcaShortfallPolicy.REJECT, OrderType.MOC, OrderType.MOC);
        assertThat(lacking.orders()).singleElement().satisfies(o -> assertThat(o.price()).isEqualByComparingTo("105.01"));
    }

    @ParameterizedTest(name = "{0}: 개장 10주 @105 뒤 마감 {1}주")
    @CsvSource({"REJECT, 0", "PARTIAL, 9"})
    void plan은_개장과_마감_규칙을_묶지_않고_개장부터_따로_계획한다(DcaShortfallPolicy policy, int closeQuantity) {
        // 입력은 마감 규칙이 먼저 — 운영 배치처럼 개장이 1,050을 쓰고 마감은 남은 950으로 판정한다
        var plan = planBuys("100", "2000", policy, OrderType.MOC, OrderType.MOO);
        assertThat(plan.orders().getFirst().orderType()).isEqualTo(OrderType.MOO);
        assertThat(plan.orders().getFirst().quantity()).isEqualTo(10);
        assertThat(plan.orders()).extracting(PlannedOrder::price).allSatisfy(p -> assertThat(p).isEqualByComparingTo("105.00"));
        assertThat(plan.orders().stream().filter(o -> o.orderType() == OrderType.MOC).mapToInt(PlannedOrder::quantity).sum()).isEqualTo(closeQuantity);
        assertThat(plan.skips()).hasSize(closeQuantity == 0 ? 1 : 0);
    }

    @Test
    void plan_마감_공통_지정가는_개장_계획분을_뺀_예수금으로_정한다() { // 3,050 − 개장 10 × 105 = 2,000 → 마감 20주 @100
        var plan = planBuys("100", "3050", DcaShortfallPolicy.REJECT, OrderType.MOO, OrderType.MOC, OrderType.MOC);
        assertThat(plan.orders()).extracting(PlannedOrder::quantity).containsExactly(10, 10, 10);
        assertThat(plan.orders()).extracting(o -> o.price().toPlainString()).containsExactly("105.00", "100.00", "100.00");
    }

    // 회차 1,000짜리 매수 규칙을 orderTypes 순서대로 계획한다
    private CycleOrderStrategy.OrderPlan planBuys(String prevClose, String cash, DcaShortfallPolicy policy, OrderType... orderTypes) {
        List<DcaCycleOrderStrategy.DcaRuleInputs> due = new ArrayList<>();
        for (OrderType type : orderTypes) {
            DcaRule rule = new DcaRule("rule-" + due.size(), OrderDirection.BUY, DcaFrequency.DAILY, null, null, type,
                    new DcaSizing(DcaSizingType.AMOUNT, new BigDecimal("1000"), null), policy, List.of());
            due.add(new DcaCycleOrderStrategy.DcaRuleInputs(rule, Currency.USD, List.of(new BigDecimal(prevClose)), null,
                    null, null, null, new BigDecimal(cash)));
        }
        return strategy.plan(new PlanCommon(new AccountBalance(0, null, BigDecimal.ZERO), StrategyTicker.UPRO, DAY, null),
                new DcaInput(due)).orElseThrow();
    }

    private CycleOrderStrategy.OrderPlan planTwoBuys(String amount1, String amount2, String cash, DcaShortfallPolicy policy) {
        DcaRule r1 = new DcaRule("11111111-1111-1111-1111-111111111111", OrderDirection.BUY, DcaFrequency.DAILY, null, null, OrderType.MOC,
                new DcaSizing(DcaSizingType.AMOUNT, new BigDecimal(amount1), null), policy, List.of());
        DcaRule r2 = new DcaRule("22222222-2222-2222-2222-222222222222", OrderDirection.BUY, DcaFrequency.DAILY, null, null, OrderType.MOC,
                new DcaSizing(DcaSizingType.AMOUNT, new BigDecimal(amount2), null), policy, List.of());
        List<DcaCycleOrderStrategy.DcaRuleInputs> due = List.of(r1, r2).stream()
                .map(r -> new DcaCycleOrderStrategy.DcaRuleInputs(r, Currency.USD, List.of(new BigDecimal("100")), null,
                        null, null, null, new BigDecimal(cash))).toList();
        return strategy.plan(new PlanCommon(new AccountBalance(0, null, BigDecimal.ZERO), StrategyTicker.UPRO, DAY, null),
                new DcaInput(due)).orElseThrow();
    }

    @Test
    void plan은_앞_BUY_규칙_계획분을_뒤_규칙_가용에서_뺀다() { // 규칙 둘 각 2주(캡가), 가용은 3주분 → 2주 + 1주
        BigDecimal cash = CAP_100.multiply(BigDecimal.valueOf(3)).add(BigDecimal.ONE);
        DcaRule r1 = new DcaRule("11111111-1111-1111-1111-111111111111", OrderDirection.BUY, DcaFrequency.DAILY, null, null, OrderType.MOC,
                new DcaSizing(DcaSizingType.AMOUNT, new BigDecimal("200"), null), DcaShortfallPolicy.PARTIAL, List.of());
        DcaRule r2 = new DcaRule("22222222-2222-2222-2222-222222222222", OrderDirection.BUY, DcaFrequency.DAILY, null, null, OrderType.MOC,
                new DcaSizing(DcaSizingType.AMOUNT, new BigDecimal("200"), null), DcaShortfallPolicy.PARTIAL, List.of());
        List<DcaCycleOrderStrategy.DcaRuleInputs> due = List.of(r1, r2).stream()
                .map(r -> new DcaCycleOrderStrategy.DcaRuleInputs(r, Currency.USD, List.of(new BigDecimal("100")), null,
                        null, null, null, cash)).toList();
        var plan = strategy.plan(new PlanCommon(new AccountBalance(0, null, BigDecimal.ZERO), StrategyTicker.UPRO, DAY, null),
                new DcaInput(due)).orElseThrow();
        assertThat(plan.orders()).extracting(PlannedOrder::quantity).containsExactly(2, 1);
    }

    private DcaRuleDecision decide(DcaRule r, String prevClose, Integer sellable) {
        return decide(r, prevClose == null ? null : List.of(new BigDecimal(prevClose)), sellable,
                r.direction() == OrderDirection.SELL ? SELL_LEDGER : null, null, null);
    }

    private DcaRuleDecision decideAt(DcaRule r, String prevClose, String currentPrice, Integer sellable) {
        return decide(r, List.of(new BigDecimal(prevClose)), sellable,
                r.direction() == OrderDirection.SELL ? SELL_LEDGER : null, null, currentPrice);
    }

    private static DcaRuleDecision.Skipped skipped(DcaSkipReason reason, String detail, String ref) {
        return new DcaRuleDecision.Skipped(KEY, reason, detail, ref == null ? null : new BigDecimal(ref));
    }

    private static DcaCondition rsi(DcaOperator op, String t) { return new DcaCondition(DcaIndicator.RSI, op, null, new BigDecimal(t)); }
    private static DcaCondition sma(DcaOperator op, int p) { return new DcaCondition(DcaIndicator.SMA, op, p, null); }
    private static DcaCondition avg(DcaOperator op, String n) { return new DcaCondition(DcaIndicator.AVG_PRICE, op, null, new BigDecimal(n)); }
    private static DcaCondition fearGreed(DcaOperator op, String t) { return new DcaCondition(DcaIndicator.FEAR_GREED, op, null, new BigDecimal(t)); }

    // n봉 완만한 상승(80.0부터 0.1씩) + 마지막 종가 — RSI 100, 마지막 종가 > SMA
    private static List<BigDecimal> rising(int n, String last) {
        List<BigDecimal> list = new java.util.ArrayList<>(IntStream.range(0, n - 1).mapToObj(i -> BigDecimal.valueOf(80 + i * 0.1)).toList());
        list.add(new BigDecimal(last));
        return list;
    }

    private static final List<BigDecimal> HUNDRED = List.of(new BigDecimal("100"));

    @Test
    void fear_greed_condition_met_plans_order() {
        DcaRuleDecision d = decide(rule(OrderDirection.BUY, "300", OrderType.MOC, fearGreed(DcaOperator.LTE, "25")), HUNDRED, null, null,
                new BigDecimal("20.50"), null);
        assertThat(d).isInstanceOf(DcaRuleDecision.Planned.class);
    }

    @Test
    void fear_greed_condition_not_met_reports_negated_detail() {
        DcaRuleDecision d = decide(rule(OrderDirection.BUY, "300", OrderType.MOC, fearGreed(DcaOperator.LTE, "25")), HUNDRED, null, null,
                new BigDecimal("45.09"), null);
        assertThat(d).isEqualTo(skipped(DcaSkipReason.CONDITION_NOT_MET, "공포탐욕지수 45.09 > 25", "100"));
    }

    @Test
    void fear_greed_equal_to_threshold_passes_lte() {
        DcaRuleDecision d = decide(rule(OrderDirection.BUY, "300", OrderType.MOC, fearGreed(DcaOperator.LTE, "25")), HUNDRED, null, null,
                new BigDecimal("25.00"), null);
        assertThat(d).isInstanceOf(DcaRuleDecision.Planned.class);
    }

    @Test
    void fear_greed_null_is_data_unavailable() {
        DcaRuleDecision d = decide(rule(OrderDirection.BUY, "300", OrderType.MOC, fearGreed(DcaOperator.GTE, "75")), HUNDRED, null, null, null, null);
        assertThat(d).isEqualTo(skipped(DcaSkipReason.DATA_UNAVAILABLE, "공포탐욕지수 조회 실패", "100"));
    }

    @Test
    void all_conditions_true_plans() {
        // 상승 시계열 → RSI 100, 종가 87.12 > SMA(20)
        DcaRuleDecision d = decide(rule(OrderDirection.BUY, "300", OrderType.MOC, rsi(DcaOperator.GTE, "70"), sma(DcaOperator.GT, 20)),
                rising(30, "87.12"), null, null, null, null);
        assertThat(d).isInstanceOf(DcaRuleDecision.Planned.class);
    }

    @Test
    void first_false_condition_is_reported_with_negated_operator() {
        DcaRuleDecision d = decide(rule(OrderDirection.BUY, "300", OrderType.MOC, rsi(DcaOperator.LTE, "35")), rising(30, "87.12"), null, null, null, null);
        assertThat(d).isEqualTo(skipped(DcaSkipReason.CONDITION_NOT_MET, "RSI(14) 100.00 > 35", "87.12"));
    }

    @Test
    void sma_detail_format() {
        DcaRuleDecision d = decide(rule(OrderDirection.BUY, "300", OrderType.MOC, sma(DcaOperator.LT, 20)), rising(30, "87.12"), null, null, null, null);
        DcaRuleDecision.Skipped s = (DcaRuleDecision.Skipped) d;
        assertThat(s.reason()).isEqualTo(DcaSkipReason.CONDITION_NOT_MET);
        assertThat(s.detail()).isEqualTo("전일 종가 $87.12 ≥ SMA(20) $82.16");
    }

    @Test
    void insufficient_candles_win_over_false_condition() {
        // RSI 조건은 거짓(100 > 35)이지만 SMA(200)이 봉 부족 → DATA_UNAVAILABLE 우선
        DcaRuleDecision d = decide(rule(OrderDirection.BUY, "300", OrderType.MOC, rsi(DcaOperator.LTE, "35"), sma(DcaOperator.LT, 200)),
                rising(30, "87.12"), null, null, null, null);
        assertThat(((DcaRuleDecision.Skipped) d).reason()).isEqualTo(DcaSkipReason.DATA_UNAVAILABLE);
    }

    @Test
    void avg_price_condition_compares_rounded_threshold() {
        // 원장 평단 85 × (1 − 5%) = 80.75, 종가 90 > 80.75 → LTE 미충족
        DcaRuleDecision d = decide(rule(OrderDirection.BUY, "300", OrderType.MOC, avg(DcaOperator.LTE, "-5")), List.of(new BigDecimal("90.00")),
                null, new AccountBalance(10, new BigDecimal("85.00"), BigDecimal.ZERO), null, null);
        assertThat(d).isEqualTo(skipped(DcaSkipReason.CONDITION_NOT_MET, "전일 종가 $90.00 > 평단 $85.00 × (1 − 5%) = $80.75", "90.00"));
    }

    @Test
    void avg_price_positive_threshold_detail() {
        DcaRuleDecision d = decide(rule(OrderDirection.SELL, "300", OrderType.MOC, avg(DcaOperator.GTE, "10")), List.of(new BigDecimal("90.00")),
                5, new AccountBalance(10, new BigDecimal("85.00"), BigDecimal.ZERO), null, null);
        assertThat(((DcaRuleDecision.Skipped) d).detail()).isEqualTo("전일 종가 $90.00 < 평단 $85.00 × (1 + 10%) = $93.50");
    }

    @Test
    void avg_price_buy_with_zero_holdings_passes() {
        DcaRuleDecision d = decide(rule(OrderDirection.BUY, "300", OrderType.MOC, avg(DcaOperator.LTE, "-5")), List.of(new BigDecimal("90.00")),
                null, new AccountBalance(0, null, BigDecimal.ZERO), null, null);
        assertThat(d).isInstanceOf(DcaRuleDecision.Planned.class);
    }

    @Test
    void avg_price_sell_with_zero_holdings_reports_no_holdings() {
        DcaRuleDecision d = decide(rule(OrderDirection.SELL, "300", OrderType.MOC, avg(DcaOperator.GTE, "10")), List.of(new BigDecimal("90.00")),
                0, new AccountBalance(0, null, BigDecimal.ZERO), null, null);
        assertThat(((DcaRuleDecision.Skipped) d).reason()).isEqualTo(DcaSkipReason.NO_HOLDINGS);
    }

    @Test
    void condition_not_met_wins_over_no_holdings_and_below_one_share() {
        // SELL 판매가능 0 + 금액 < 종가지만 RSI 조건 거짓이 먼저
        DcaRuleDecision d = decide(rule(OrderDirection.SELL, "50", OrderType.MOC, rsi(DcaOperator.LTE, "35")), rising(30, "87.12"),
                0, SELL_LEDGER, null, null);
        assertThat(((DcaRuleDecision.Skipped) d).reason()).isEqualTo(DcaSkipReason.CONDITION_NOT_MET);
    }

    @Test
    void buy_quantity_is_floor_of_amount_over_prev_close_with_cap_price() {
        DcaRuleDecision.Planned p = (DcaRuleDecision.Planned) decide(rule(OrderDirection.BUY, "300", OrderType.MOC), "87.12", null);
        assertThat(p.quantity()).isEqualByComparingTo("3");
        assertThat(p.limitPrice()).isEqualByComparingTo("91.48"); // 87.12 × 1.05 HALF_UP — PriceCapPolicy 결과와 일치해야 함
        assertThat(p.direction()).isEqualTo(OrderDirection.BUY);
        assertThat(p.ruleKey()).isEqualTo(KEY);
    }

    @Test
    void rule_timing_and_leg() {
        assertThat(rule(OrderDirection.BUY, "300", OrderType.MOO).timing()).isEqualTo(OrderTiming.AT_OPEN);
        assertThat(rule(OrderDirection.BUY, "300", OrderType.MOC).timing()).isEqualTo(OrderTiming.AT_CLOSE);
        assertThat(rule(OrderDirection.BUY, "300", OrderType.MOC).orderLeg()).isEqualTo("DCA_" + KEY);
    }

    @Test
    void below_one_share_skips() {
        DcaRuleDecision d = decide(rule(OrderDirection.BUY, "50", OrderType.MOC), "87.12", null);
        assertThat(d).isEqualTo(skipped(DcaSkipReason.BELOW_ONE_SHARE, "회차 금액 < 기준가 $87.12", "87.12"));
    }

    @Test
    void buy_uses_current_price_when_above_prev_close() {
        DcaRuleDecision.Planned p = (DcaRuleDecision.Planned) decideAt(rule(OrderDirection.BUY, "1000", OrderType.MOO), "87.12", "95", null);
        assertThat(p.quantity()).isEqualByComparingTo("10");              // floor(1000 / 95), 전일 종가 기준이면 11
        assertThat(p.limitPrice()).isEqualByComparingTo("99.75");         // 95 × 1.05
        assertThat(p.referencePrice()).isEqualByComparingTo("95");
    }

    @Test
    void buy_keeps_prev_close_when_current_price_is_lower() {
        DcaRuleDecision.Planned p = (DcaRuleDecision.Planned) decideAt(rule(OrderDirection.BUY, "1000", OrderType.MOO), "87.12", "80", null);
        assertThat(p.quantity()).isEqualByComparingTo("11");
        assertThat(p.limitPrice()).isEqualByComparingTo("91.48");
        assertThat(p.referencePrice()).isEqualByComparingTo("87.12");
    }

    @Test
    void buy_falls_back_to_prev_close_when_current_price_missing_or_zero() {
        for (String current : new String[]{null, "0"}) {
            DcaRuleDecision.Planned p = (DcaRuleDecision.Planned) decideAt(rule(OrderDirection.BUY, "1000", OrderType.MOO), "87.12", current, null);
            assertThat(p.quantity()).isEqualByComparingTo("11");
            assertThat(p.limitPrice()).isEqualByComparingTo("91.48");
            assertThat(p.referencePrice()).isEqualByComparingTo("87.12");
        }
    }

    @Test
    void below_one_share_reports_current_price_basis() {
        DcaRuleDecision d = decideAt(rule(OrderDirection.BUY, "90", OrderType.MOO), "87.12", "95.0039", null);
        assertThat(d).isEqualTo(skipped(DcaSkipReason.BELOW_ONE_SHARE, "회차 금액 < 기준가 $95.00", "95.0039"));
    }

    @Test
    void sell_ignores_current_price() {
        DcaRuleDecision.Planned p = (DcaRuleDecision.Planned) decideAt(rule(OrderDirection.SELL, "1000", OrderType.MOC), "100", "120", 50);
        assertThat(p.quantity()).isEqualByComparingTo("10");
        assertThat(p.limitPrice()).isEqualByComparingTo("100");
        assertThat(p.referencePrice()).isEqualByComparingTo("100");
    }

    @Test
    void missing_prev_close_is_data_unavailable() {
        assertThat(((DcaRuleDecision.Skipped) decide(rule(OrderDirection.BUY, "300", OrderType.MOC), null, null)).reason())
                .isEqualTo(DcaSkipReason.DATA_UNAVAILABLE);
    }

    @Test
    void sell_partial_caps_to_sellable_and_uses_prev_close_price() {
        DcaRuleDecision.Planned p = (DcaRuleDecision.Planned) decide(rule(OrderDirection.SELL, "1000", OrderType.MOC), "100", 4);
        assertThat(p.quantity()).isEqualByComparingTo("4");
        assertThat(p.limitPrice()).isEqualByComparingTo("100");
    }

    @Test
    void sell_with_no_sellable_skips_no_holdings() {
        assertThat(((DcaRuleDecision.Skipped) decide(rule(OrderDirection.SELL, "1000", OrderType.MOC), "100", 0)).reason())
                .isEqualTo(DcaSkipReason.NO_HOLDINGS);
    }

    @Test
    void sell_below_one_share_with_zero_sellable_is_no_holdings() {
        assertThat(((DcaRuleDecision.Skipped) decide(rule(OrderDirection.SELL, "50", OrderType.MOC), "87.12", 0)).reason())
                .isEqualTo(DcaSkipReason.NO_HOLDINGS);
    }

    @Test
    void 주식_plan은_규칙의_MOO_MOC를_그대로_정수_수량으로_주문한다() {
        // MOO BUY·MOC BUY·MOC SELL 각 300 / 전일 종가 87.12 → 3주, BUY는 캡가 91.48, SELL은 전일 종가
        DcaRule moo = new DcaRule("11111111-1111-1111-1111-111111111111", OrderDirection.BUY, DcaFrequency.DAILY, null, null, OrderType.MOO,
                new DcaSizing(DcaSizingType.AMOUNT, new BigDecimal("300"), null), DcaShortfallPolicy.PARTIAL, List.of());
        DcaRule mocBuy = new DcaRule("22222222-2222-2222-2222-222222222222", OrderDirection.BUY, DcaFrequency.DAILY, null, null, OrderType.MOC,
                new DcaSizing(DcaSizingType.AMOUNT, new BigDecimal("300"), null), DcaShortfallPolicy.PARTIAL, List.of());
        DcaRule mocSell = new DcaRule("33333333-3333-3333-3333-333333333333", OrderDirection.SELL, DcaFrequency.DAILY, null, null, OrderType.MOC,
                new DcaSizing(DcaSizingType.AMOUNT, new BigDecimal("300"), null), DcaShortfallPolicy.PARTIAL, List.of());
        List<DcaCycleOrderStrategy.DcaRuleInputs> due = List.of(moo, mocBuy, mocSell).stream()
                .map(r -> new DcaCycleOrderStrategy.DcaRuleInputs(r, Currency.USD, List.of(new BigDecimal("87.12")), SELL_LEDGER,
                        r.direction() == OrderDirection.SELL ? BigDecimal.valueOf(10) : null, null, null,
                        r.direction() == OrderDirection.BUY ? new BigDecimal("100000") : null)).toList();
        var plan = strategy.plan(new PlanCommon(SELL_LEDGER, StrategyTicker.UPRO, DAY, null), new DcaInput(due)).orElseThrow();

        assertThat(plan.skips()).isEmpty();
        assertThat(plan.orders()).extracting(PlannedOrder::orderType, PlannedOrder::timing, PlannedOrder::direction, PlannedOrder::quantity)
                .containsExactly(
                        org.assertj.core.groups.Tuple.tuple(OrderType.MOO, OrderTiming.AT_OPEN, OrderDirection.BUY, 3),
                        org.assertj.core.groups.Tuple.tuple(OrderType.MOC, OrderTiming.AT_CLOSE, OrderDirection.BUY, 3),
                        org.assertj.core.groups.Tuple.tuple(OrderType.MOC, OrderTiming.AT_CLOSE, OrderDirection.SELL, 3));
        assertThat(plan.orders()).extracting(PlannedOrder::price)
                .usingElementComparator(BigDecimal::compareTo)
                .containsExactly(new BigDecimal("91.48"), new BigDecimal("91.48"), new BigDecimal("87.12"));
    }

    @Test
    void 주식_계획_수량은_소수_자릿수가_없다() {
        // 나누어떨어지지 않는 금액(300 / 87.12 = 3.44…)과 보유 비율(1000 × 25% = 250)에서 수량 scale 0 — 코인 수량 단위가 섞이면 실패
        DcaRuleDecision.Planned buy = (DcaRuleDecision.Planned) decide(rule(OrderDirection.BUY, "300", OrderType.MOC), "87.12", null);
        DcaRuleDecision.Planned sellAmount = (DcaRuleDecision.Planned) decide(rule(OrderDirection.SELL, "300", OrderType.MOC), "87.12", 1000);
        DcaRule percentSell = new DcaRule(KEY, OrderDirection.SELL, DcaFrequency.DAILY, null, null, OrderType.MOC,
                new DcaSizing(DcaSizingType.HOLDING_PERCENT, null, new BigDecimal("25")), DcaShortfallPolicy.PARTIAL, List.of());
        DcaRuleDecision.Planned sellPercent = (DcaRuleDecision.Planned) decide(percentSell, "87.12", 1000);

        assertThat(buy.quantity()).isEqualTo(new BigDecimal("3"));
        assertThat(sellAmount.quantity()).isEqualTo(new BigDecimal("3"));
        assertThat(sellPercent.quantity()).isEqualTo(new BigDecimal("250"));
        assertThat(List.of(buy, sellAmount, sellPercent)).allSatisfy(p -> {
            assertThat(p.quantity().scale()).isZero();
        });
    }

    @Test
    void policy_flags() {
        assertThat(strategy.capability().endsCycleOnLiquidation()).isFalse();
        assertThat(strategy.needsCapCheck(PlanState.NONE)).isFalse();
    }
}
