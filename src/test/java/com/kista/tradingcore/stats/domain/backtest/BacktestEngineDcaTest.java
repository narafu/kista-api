package com.kista.tradingcore.stats.domain.backtest;

import com.kista.shared.kernel.DcaFrequency;
import com.kista.shared.kernel.DcaIndicator;
import com.kista.shared.kernel.DcaOperator;
import com.kista.shared.kernel.DcaShortfallPolicy;
import com.kista.shared.kernel.DcaSizingType;
import com.kista.shared.kernel.DcaSkipReason;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.matching.domain.model.DcaCondition;
import com.kista.tradingcore.matching.domain.model.DcaRule;
import com.kista.tradingcore.matching.domain.model.DcaSizing;
import com.kista.tradingcore.matching.domain.model.DcaStrategyConfig;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import com.kista.tradingcore.matching.domain.strategy.DcaCycleOrderStrategy;
import com.kista.tradingcore.stats.domain.model.DailyCandle;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

// BacktestEngine DCA 경로 — 합성 일봉, 판정은 운영 커널(DcaCycleOrderStrategy) 그대로
class BacktestEngineDcaTest {

    private final BacktestEngine engine = new BacktestEngine(new CycleOrderStrategies(List.of(new DcaCycleOrderStrategy())));

    private static final DailyCandle PLAN_ONLY = flat("2025-02-28", 50); // 시작일 직전 금요일

    private static DailyCandle flat(String date, double close) {
        BigDecimal c = BigDecimal.valueOf(close);
        return new DailyCandle(LocalDate.parse(date), c, c.add(BigDecimal.ONE), c.subtract(BigDecimal.ONE), c);
    }

    // 2025-03-03(월) ~ 03-07(금), 종가 50 고정
    private static List<DailyCandle> week(double... closes) {
        List<DailyCandle> candles = new ArrayList<>();
        for (int i = 0; i < closes.length; i++) {
            candles.add(flat(LocalDate.parse("2025-03-03").plusDays(i).toString(), closes[i]));
        }
        return candles;
    }

    private static DcaRule dailyBuy(String amount, DcaCondition... conditions) {
        return new DcaRule("rule-1", OrderDirection.BUY, DcaFrequency.DAILY, null, null, OrderType.MOC,
                new DcaSizing(DcaSizingType.AMOUNT, new BigDecimal(amount), null), DcaShortfallPolicy.PARTIAL, List.of(conditions));
    }

    private static DcaBacktestCommand command(String seed, DcaCashFlowMode mode, DcaRule... rules) {
        return new DcaBacktestCommand(StrategyTicker.UPRO, LocalDate.parse("2025-03-03"), LocalDate.parse("2025-03-07"),
                new BigDecimal(seed), null, null, mode, new DcaStrategyConfig(List.of(rules)));
    }

    // 지표 일봉 = 체결 일봉(배당 없음), 개장일 = 받은 일봉 날짜
    private static DcaMarketInputs inputs(List<DailyCandle> candles, Map<LocalDate, BigDecimal> fearGreed) {
        List<DailyCandle> indicator = new ArrayList<>();
        indicator.add(PLAN_ONLY);
        indicator.addAll(candles);
        Set<LocalDate> sessions = indicator.stream().map(DailyCandle::date).collect(Collectors.toSet());
        return new DcaMarketInputs(indicator, PLAN_ONLY, fearGreed, sessions::contains);
    }

    @Test
    @DisplayName("회차마다 입금 — 시드 0에서 매 회차 규칙 금액만 넣어도 지정가를 낮춰 계획 수량을 내고, 시작일 회차는 직전 세션에 계획해 첫날 체결한다")
    void 회차마다_입금하고_첫날부터_체결한다() {
        List<DailyCandle> candles = week(50, 50, 50, 50, 50);

        BacktestEngine.Output output = engine.runDca(candles,
                command("0", DcaCashFlowMode.DEPOSIT_PER_ROUND, dailyBuy("200")), inputs(candles, Map.of()));

        DcaBacktestStats dca = output.dca();
        // 200 ÷ 50 = 4주, 예수금 200 < 4 × 52.5(캡가)라 지정가를 200 ÷ 4 = 50.00(기준가)으로 낮춰 4주를 낸다 — 부족분 충전 없음
        assertThat(dca.totalDeposited()).isEqualByComparingTo("1000"); // 5회차 × 200
        assertThat(dca.totalBuyQuantity()).isEqualTo(20);              // 매 회차 계획 수량 4주를 다 산다
        assertThat(dca.endingCash()).isEqualByComparingTo("0.00");
        assertThat(output.warnings()).noneMatch(w -> w.contains("부족분"));
        assertThat(dca.roundCount()).isEqualTo(5);
        assertThat(dca.orderedCount()).isEqualTo(5);
        assertThat(dca.filledCount()).isEqualTo(5);
        assertThat(dca.unfilledCount()).isZero();
        assertThat(dca.averageBuyPrice()).isEqualByComparingTo("50.00");
        assertThat(dca.principalReturnRate()).isEqualByComparingTo("0"); // 가격 고정 — 넣은 돈 그대로
        assertThat(output.points().getFirst().principal()).isEqualByComparingTo("200"); // 첫날 회차 입금이 첫 점에 보인다
        assertThat(output.points().getLast().principal()).isEqualByComparingTo("1000");
        assertThat(dca.rules()).singleElement().satisfies(r -> {
            assertThat(r.ruleNumber()).isEqualTo(1);
            assertThat(r.filledCount()).isEqualTo(5);
        });
    }

    @Test
    @DisplayName("시작 예수금만 — 입금 없이 시드로만 산다")
    void 시작_예수금만_쓰면_입금이_없다() {
        List<DailyCandle> candles = week(50, 50, 50, 50, 50);

        BacktestEngine.Output output = engine.runDca(candles,
                command("1000", DcaCashFlowMode.SEED_ONLY, dailyBuy("200")), inputs(candles, Map.of()));

        assertThat(output.dca().totalDeposited()).isEqualByComparingTo("0"); // 부족분 충전도 없다
        assertThat(output.points().getLast().principal()).isEqualByComparingTo("1000");
        assertThat(output.warnings()).noneMatch(w -> w.contains("부족분"));
        // 마지막 회차는 예수금 200만 남아도 지정가를 기준가로 낮춰 4주를 산다(캡가로만 내면 3주)
        assertThat(output.dca().filledCount()).isEqualTo(5);
        assertThat(output.dca().totalBuyQuantity()).isEqualTo(20);
        assertThat(output.dca().endingCash()).isEqualByComparingTo("0.00");
    }

    @Test
    @DisplayName("MOC 매수는 종가가 전일 종가 기준 캡을 넘으면 미체결로 센다")
    void MOC_매수가_캡을_넘으면_미체결() {
        // 03-05 종가 60 > 지정가(예수금 200에 맞춰 기준가 50까지 낮춤) — 03-04에 계획한 주문이 체결되지 않는다
        List<DailyCandle> candles = week(50, 50, 60, 60, 60);

        DcaBacktestStats dca = engine.runDca(candles,
                command("0", DcaCashFlowMode.DEPOSIT_PER_ROUND, dailyBuy("200")), inputs(candles, Map.of())).dca();

        assertThat(dca.orderedCount()).isEqualTo(5);
        assertThat(dca.unfilledCount()).isEqualTo(1);
        assertThat(dca.filledCount()).isEqualTo(4);
    }

    @Test
    @DisplayName("MOO 매수는 그날 시가가 전일 종가보다 높으면 시가를 기준가로 삼아 갭 상승일에도 줄어든 수량으로 체결한다")
    void MOO_매수는_시가를_기준가로_쓴다() {
        List<DailyCandle> candles = week(50, 50, 60, 60, 60); // 03-05 시가 60 > 전일 종가 캡 52.50
        DcaRule moo = new DcaRule("rule-1", OrderDirection.BUY, DcaFrequency.DAILY, null, null, OrderType.MOO,
                new DcaSizing(DcaSizingType.AMOUNT, new BigDecimal("200"), null), DcaShortfallPolicy.PARTIAL, List.of());

        DcaBacktestStats dca = engine.runDca(candles,
                command("0", DcaCashFlowMode.DEPOSIT_PER_ROUND, moo), inputs(candles, Map.of())).dca();

        assertThat(dca.filledCount()).isEqualTo(5);
        // 앞 두 날은 지정가를 기준가 50으로 낮춰 4주, 갭 뒤는 기준가 60으로 3주(캡가 63)
        assertThat(dca.totalBuyQuantity()).isEqualTo(4 + 4 + 3 + 3 + 3);
    }

    @Test
    @DisplayName("개장·마감 매수가 같은 날이면 개장이 캡가로 먼저 잡은 뒤 마감도 계획 수량을 내도록 부족분을 충전한다")
    void 개장과_마감_매수가_함께면_개장_캡가까지_충전한다() {
        List<DailyCandle> candles = week(50, 50, 50, 50, 50);
        DcaRule moo = new DcaRule("rule-2", OrderDirection.BUY, DcaFrequency.DAILY, null, null, OrderType.MOO,
                new DcaSizing(DcaSizingType.AMOUNT, new BigDecimal("200"), null), DcaShortfallPolicy.REJECT, List.of());

        BacktestEngine.Output output = engine.runDca(candles,
                command("0", DcaCashFlowMode.DEPOSIT_PER_ROUND, dailyBuy("200"), moo), inputs(candles, Map.of()));

        // 필요 금액 = 개장 4 × 52.5 + 마감 4 × 50 = 410 → 첫 회차만 10을 더 넣고, 체결 뒤 남은 10이 다음 회차 여유가 된다
        assertThat(output.dca().totalDeposited()).isEqualByComparingTo("2010");
        assertThat(output.dca().totalBuyQuantity()).isEqualTo(40);
        assertThat(output.dca().skips()).isEmpty();

        // 마감 규칙이 조건 미충족(공포탐욕 80 ≥ 50)이면 개장은 기준가까지만 있으면 되므로 충전하지 않는다
        DcaCondition fearful = new DcaCondition(DcaIndicator.FEAR_GREED, DcaOperator.LT, null, new BigDecimal("50"));
        Map<LocalDate, BigDecimal> greedy = inputs(candles, Map.of()).indicatorCandles().stream()
                .collect(Collectors.toMap(DailyCandle::date, c -> new BigDecimal("80")));
        DcaBacktestStats closeSkipped = engine.runDca(candles,
                command("0", DcaCashFlowMode.DEPOSIT_PER_ROUND, dailyBuy("200", fearful), moo), inputs(candles, greedy)).dca();
        assertThat(closeSkipped.totalDeposited()).isEqualByComparingTo("2000"); // 5회차 × 400
        assertThat(closeSkipped.totalBuyQuantity()).isEqualTo(20);
    }

    @Test
    @DisplayName("공포탐욕 값이 없는 회차는 데이터 결측으로 건너뛰고 경고 1건으로 요약한다")
    void 공포탐욕_결측은_건너뛰고_경고한다() {
        List<DailyCandle> candles = week(50, 50, 50, 50, 50);
        DcaCondition fearful = new DcaCondition(DcaIndicator.FEAR_GREED, DcaOperator.LT, null, new BigDecimal("50"));
        // 02-28·03-03 장 값만 있다 → 03-03·03-04 회차만 판정, 나머지 3회차 결측
        Map<LocalDate, BigDecimal> fearGreed = Map.of(
                LocalDate.parse("2025-02-28"), new BigDecimal("20"),
                LocalDate.parse("2025-03-03"), new BigDecimal("20"));

        BacktestEngine.Output output = engine.runDca(candles,
                command("0", DcaCashFlowMode.DEPOSIT_PER_ROUND, dailyBuy("200", fearful)), inputs(candles, fearGreed));

        assertThat(output.dca().orderedCount()).isEqualTo(2);
        assertThat(output.dca().skips()).containsExactly(new DcaBacktestStats.SkipCount(DcaSkipReason.DATA_UNAVAILABLE, 3));
        assertThat(output.warnings()).anyMatch(w -> w.startsWith("2025-03-05 ~ 2025-03-07 사이 3건"));
        // 건너뛴 회차도 회차 금액 입금은 일정대로, 부족분 충전은 없다
        assertThat(output.dca().totalDeposited()).isEqualByComparingTo("1000");
    }
}
