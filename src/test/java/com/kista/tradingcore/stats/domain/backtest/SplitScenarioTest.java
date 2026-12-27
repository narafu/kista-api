package com.kista.tradingcore.stats.domain.backtest;

import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.tradingcore.matching.domain.strategy.InfiniteStrategy;
import com.kista.tradingcore.stats.domain.backtest.SplitScenario.Mode;
import com.kista.tradingcore.stats.domain.backtest.SplitScenario.Result;
import com.kista.tradingcore.stats.domain.backtest.SplitScenario.Setup;
import com.kista.tradingcore.trading.domain.model.SplitRatio;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static com.kista.tradingcore.stats.domain.backtest.SplitScenario.DAYS;
import static com.kista.tradingcore.stats.domain.backtest.SplitScenario.EVE;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

// 분할·병합을 환산한 원장의 수량과 그 원장으로 내는 첫 주문을 본다
// 수량 비교: 환산 뒤 원장과 증권사는 같은 체결을 받아 차이가 변하지 않는다 — 차이는 환산 시점(과 막지 않은 사이의 체결)에서만 생기고,
// 뒤 세션까지 비교해도 환산 뒤 매매를 검사하지는 않는다. 평단·별지점·VR 평가 종가는 첫 주문 비교가 본다
// 대조군(미환산·늦은 환산·중복 환산)은 반드시 어긋나야 검사가 살아 있다
class SplitScenarioTest {

    private static final SplitRatio SPLIT = new SplitRatio(BigDecimal.ONE, BigDecimal.TWO);   // 1→2 분할
    private static final SplitRatio REVERSE = new SplitRatio(BigDecimal.TWO, BigDecimal.ONE); // 2→1 병합
    private static final BigDecimal CENT = new BigDecimal("0.01"); // 가격 최소 단위

    static Stream<Arguments> 전략과_비율() {
        return Arrays.stream(Setup.values())
                .flatMap(setup -> Stream.of(Arguments.of(setup, SPLIT), Arguments.of(setup, REVERSE)));
    }

    @ParameterizedTest
    @MethodSource("전략과_비율")
    void 당일_환산하면_환산_시점부터_증권사_수량과_같다(Setup setup, SplitRatio ratio) {
        assertMatches(setup, ratio, new Mode(0, 0, 1));
    }

    @ParameterizedTest
    @MethodSource("전략과_비율")
    void 며칠_막았다가_환산해도_환산_시점부터_증권사_수량과_같다(Setup setup, SplitRatio ratio) {
        for (int days : List.of(1, 3, 5)) {
            assertMatches(setup, ratio, new Mode(days, days, 1));
        }
    }

    @ParameterizedTest
    @MethodSource("전략과_비율")
    void 환산하지_않으면_수량이_어긋난다(Setup setup, SplitRatio ratio) {
        assertDiverges(setup, ratio, new Mode(0, -1, 0));
    }

    @ParameterizedTest
    @MethodSource("전략과_비율")
    void 막지_않고_3일_늦게_환산하면_그사이_체결만큼_수량이_어긋난다(Setup setup, SplitRatio ratio) {
        assertDiverges(setup, ratio, new Mode(0, 3, 1));
    }

    @ParameterizedTest
    @MethodSource("전략과_비율")
    void 두_번_환산하면_수량이_어긋난다(Setup setup, SplitRatio ratio) {
        assertDiverges(setup, ratio, new Mode(0, 0, 2));
    }

    @ParameterizedTest
    @MethodSource("전략과_비율")
    void 환산_뒤_첫_주문은_분할이_없을_때의_주문을_비율로_바꾼_것과_같다(Setup setup, SplitRatio ratio) {
        for (int days : List.of(0, 1, 3, 5)) {
            Result expected = SplitScenario.runWithoutSplit(setup, days);
            Result actual = run(setup, ratio, new Mode(days, days, 1));
            String context = "%s %s→%s %d세션 막음".formatted(setup, ratio.from(), ratio.to(), days);
            assertThat(expected.firstOrders()).as("%s — 매수와 매도가 모두 있어야 한다", context)
                    .extracting(PlannedOrder::direction).contains(OrderDirection.BUY, OrderDirection.SELL);
            if (setup == Setup.VR) assertSameBands(context, ratio, expected, actual, EVE + days);
            else assertSameOrders(context, ratio, expected, actual);
        }
    }

    // 주문(leg)마다 수량은 비율로 바꾼 뒤 1주 미만 내림 차이, 가격은 센트 반올림 차이만 허용한다
    private static void assertSameOrders(String context, SplitRatio ratio, Result expected, Result actual) {
        Map<String, PlannedOrder> actualByLeg = byLeg(actual);
        Map<String, PlannedOrder> expectedByLeg = byLeg(expected);
        assertThat(actualByLeg.keySet()).as("%s — 주문 구성", context).isEqualTo(expectedByLeg.keySet());
        expectedByLeg.forEach((leg, before) -> {
            PlannedOrder after = actualByLeg.get(leg);
            // 분할 전 수량 q는 [q, q+1)을 내린 값이라 분할 뒤 수량은 [q×비율, (q+1)×비율)을 내린 값이다
            // 1→2면 2q 또는 2q+1, 2→1이면 q÷2 내림 하나뿐이다
            int min = convert(before.quantity(), ratio, RoundingMode.DOWN);
            int max = convert(before.quantity() + 1, ratio, RoundingMode.UP) - 1;
            int slack = quantitySlack(leg);
            assertThat(after.quantity()).as("%s — %s 수량 (분할 없음 %s, 분할 %s)", context, leg, before, after)
                    .isBetween(min - slack, max + slack);
            assertThat(after.price()).as("%s — %s 가격 (분할 없음 %s, 분할 %s)", context, leg, before, after)
                    .isCloseTo(convertPrice(before.price(), ratio), within(priceTolerance(leg, ratio, after.price())));
        });
    }

    // 보정 매수는 항상 1주이고 가격이 1회분 ÷ (누적 수량 + 1)이라 비율로 바뀌지 않는다 — 비교에서 뺀다
    private static Map<String, PlannedOrder> byLeg(Result result) {
        return result.firstOrders().stream().filter(o -> !InfiniteStrategy.isCorrectionLeg(o.orderLeg()))
                .collect(Collectors.toMap(PlannedOrder::orderLeg, o -> o));
    }

    // 다른 주문의 내림 끝수를 받는 주문만 1주 더 허용한다
    // PRIVACY 매수는 보유 차이와 버린 소수점 합을 가장 싼 매수에 더하고, INFINITE 지정가 매도는 보유에서 1/4(내림)을 뺀 나머지다
    private static int quantitySlack(String leg) {
        return leg.startsWith("PRIVACY_BUY") || leg.equals("INFINITE_LIMIT_SELL") ? 1 : 0;
    }

    // 분할 전후 가격의 센트 반올림과 1틱 차감 — 병합의 INFINITE 일반모드는 버린 끝수로 회차(T)가 조금 달라져 가격의 0.1%를 더한다
    private static BigDecimal priceTolerance(String leg, SplitRatio ratio, BigDecimal price) {
        BigDecimal cents = CENT.add(convertPrice(CENT, ratio));
        return ratio.isReverse() && leg.startsWith("INFINITE_") ? cents.add(price.multiply(new BigDecimal("0.001"))) : cents;
    }

    // VR은 단마다 1주·최대 20단이라 수량과 합계가 비율로 바뀌지 않는다 — 첫 단 가격 × 보유 = 밴드(달러)는 분할과 무관해 이것을 비교한다
    private static void assertSameBands(String context, SplitRatio ratio, Result expected, Result actual, int day) {
        for (String leg : List.of("VR_BUY_01", "VR_SELL_01")) {
            BigDecimal before = byLeg(expected).get(leg).price();
            BigDecimal after = byLeg(actual).get(leg).price();
            BigDecimal beforeHoldings = expected.ledger().get(day);
            BigDecimal afterHoldings = actual.ledger().get(day);
            // 단가의 반 센트 반올림 × 보유. 병합은 버린 반 주의 평가금이 V′에 1/(2√G)만큼 들어가 1주 가격의 1/10까지 더한다
            BigDecimal tolerance = new BigDecimal("0.005").multiply(beforeHoldings.add(afterHoldings))
                    .add(ratio.isReverse() ? after.movePointLeft(1) : BigDecimal.ZERO);
            assertThat(after.multiply(afterHoldings)).as("%s — %s 밴드 (분할 없음 %s×%s, 분할 %s×%s)",
                            context, leg, before, beforeHoldings, after, afterHoldings)
                    .isCloseTo(before.multiply(beforeHoldings), within(tolerance));
        }
    }

    private static int convert(int quantity, SplitRatio ratio, RoundingMode rounding) {
        return BigDecimal.valueOf(quantity).multiply(ratio.to()).divide(ratio.from(), 0, rounding).intValueExact();
    }

    private static BigDecimal convertPrice(BigDecimal price, SplitRatio ratio) {
        return price.multiply(ratio.from()).divide(ratio.to(), 4, RoundingMode.HALF_UP);
    }

    private static void assertMatches(Setup setup, SplitRatio ratio, Mode mode) {
        Result result = run(setup, ratio, mode);
        OptionalInt day = firstMismatch(result, mode);
        assertThat(day).as(() -> describe(setup, ratio, mode) + (day.isEmpty() ? "" : " — %d번째 세션부터 원장 %s주, 증권사 %s주".formatted(
                day.getAsInt(), result.ledger().get(day.getAsInt()), result.broker().get(day.getAsInt())))).isEmpty();
    }

    private static void assertDiverges(Setup setup, SplitRatio ratio, Mode mode) {
        assertThat(firstMismatch(run(setup, ratio, mode), mode))
                .as("%s — 대조군인데 %d세션 동안 원장과 증권사 수량이 같다", describe(setup, ratio, mode), DAYS).isPresent();
    }

    // 분할일에 보유와 주문이 있어야 비교가 뜻을 갖는다 — 병합은 끝수가 생기는 홀수 보유여야 한다
    private static Result run(Setup setup, SplitRatio ratio, Mode mode) {
        Result unsplit = SplitScenario.runWithoutSplit(setup, 0);
        BigDecimal holdings = unsplit.ledger().get(EVE);
        assertThat(holdings).as("%s 분할 전날 보유", setup).isPositive();
        assertThat(holdings.toBigInteger().testBit(0)).as("%s 분할 전날 보유 %s주는 홀수", setup, holdings).isTrue();
        assertThat(unsplit.firstOrders()).as("%s 분할일 주문", setup).isNotEmpty();
        return SplitScenario.run(setup, ratio, mode);
    }

    // 원장과 증권사 수량이 처음 어긋난 세션 — 분할 뒤 환산 전 세션은 단위가 달라 비교하지 않는다
    private static OptionalInt firstMismatch(Result result, Mode mode) {
        return IntStream.range(0, DAYS)
                .filter(day -> day < EVE || day >= EVE + mode.convertAt())
                .filter(day -> result.ledger().get(day).compareTo(result.broker().get(day)) != 0)
                .findFirst();
    }

    private static String describe(Setup setup, SplitRatio ratio, Mode mode) {
        return "%s %s→%s %s".formatted(setup, ratio.from(), ratio.to(), mode);
    }
}
