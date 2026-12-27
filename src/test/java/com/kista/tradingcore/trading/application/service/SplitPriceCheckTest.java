package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.broker.domain.model.SplitProbe;
import com.kista.tradingcore.trading.application.service.SplitPriceCheck.NoData;
import com.kista.tradingcore.trading.application.service.SplitPriceCheck.Normal;
import com.kista.tradingcore.trading.application.service.SplitPriceCheck.NotAdjustedYet;
import com.kista.tradingcore.trading.application.service.SplitPriceCheck.Unknown;
import com.kista.tradingcore.trading.application.service.SplitPriceCheck.Verdict;
import com.kista.tradingcore.trading.domain.model.SplitRatio;
import com.kista.tradingcore.trading.domain.model.StockSplit;
import com.kista.tradingcore.trading.domain.model.StockSplitSource;
import com.kista.tradingcore.trading.domain.model.StockSplitStatus;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.NavigableMap;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

// RAW 종가는 100, SPLIT 종가는 관측 비율(RAW÷SPLIT)로 만든다. 세션은 11-02(월)~11-13(금) 10개, 이번 세션은 11-16(월)
class SplitPriceCheckTest {

    private static final LocalDate SESSION = LocalDate.of(2026, 11, 16);
    private static final List<LocalDate> SESSIONS = IntStream.of(2, 3, 4, 5, 6, 9, 10, 11, 12, 13)
            .mapToObj(day -> LocalDate.of(2026, 11, day)).toList();
    private static final Normal NORMAL = new Normal();

    // 오래된 세션부터 (비율, 세션 수)를 이어 붙인다
    private static SplitProbe observed(Object... ratioAndCount) {
        NavigableMap<LocalDate, BigDecimal> raw = new TreeMap<>();
        NavigableMap<LocalDate, BigDecimal> split = new TreeMap<>();
        for (int i = 0; i < ratioAndCount.length; i += 2) {
            for (int n = 0; n < (int) ratioAndCount[i + 1]; n++) {
                LocalDate date = SESSIONS.get(raw.size());
                raw.put(date, new BigDecimal("100"));
                split.put(date, new BigDecimal("100").divide(new BigDecimal((String) ratioAndCount[i]), 10, RoundingMode.HALF_UP));
            }
        }
        return new SplitProbe(raw, split);
    }

    private static StockSplit split(LocalDate exDate, String from, String to) {
        return split(exDate, new SplitRatio(new BigDecimal(from), new BigDecimal(to)), StockSplitStatus.DETECTED);
    }

    private static StockSplit split(LocalDate exDate, SplitRatio ratio, StockSplitStatus status) {
        return new StockSplit(UUID.randomUUID(), StrategyTicker.TQQQ, exDate, ratio, StockSplitSource.CORPORATE_ACTION, null, status);
    }

    private static final SplitRatio ONE_TO_TWO = new SplitRatio(BigDecimal.ONE, BigDecimal.TWO);

    private static Verdict check(SplitProbe probe, StockSplit... known) {
        return SplitPriceCheck.check(probe, List.of(known), SESSION, SESSIONS.getFirst());
    }

    private static void assertUnknown(Verdict verdict, LocalDate exDate, String ratio) {
        assertThat(verdict).isInstanceOfSatisfying(Unknown.class, unknown -> {
            assertThat(unknown.exDate()).isEqualTo(exDate);
            assertThat(unknown.observedRatio()).isEqualByComparingTo(ratio);
        });
    }

    private static void assertNotAdjusted(Verdict verdict, LocalDate exDate, String divisor) {
        assertThat(verdict).isInstanceOfSatisfying(NotAdjustedYet.class, late -> {
            assertThat(late.exDate()).isEqualTo(exDate);
            assertThat(late.divisor()).isEqualByComparingTo(divisor);
        });
    }

    @Test
    void 분할이_없으면_정상() {
        assertThat(check(observed("1", 10))).isEqualTo(NORMAL);
    }

    @Test
    void 분할일_개장_전에_조정됐으면_정상() {
        assertThat(check(observed("2", 10), split(SESSION, "1", "2"))).isEqualTo(NORMAL);
    }

    @Test
    void 분할일_개장_전에_조정되지_않았으면_조정_전() {
        assertNotAdjusted(check(observed("1", 10), split(SESSION, "1", "2")), SESSION, "2");
    }

    @Test
    void 사흘_지난_분할은_분할일_전_세션만_비율이_다르면_정상() {
        assertThat(check(observed("2", 7, "1", 3), split(SESSIONS.get(7), "1", "2"))).isEqualTo(NORMAL);
    }

    @Test
    void 사흘이_지나도_조정되지_않았으면_조정_전() {
        assertNotAdjusted(check(observed("1", 10), split(SESSIONS.get(7), "1", "2")), SESSIONS.get(7), "2");
    }

    @Test
    void 공시_없이_당일_조정됐으면_이번_세션_분할로_본다() {
        assertUnknown(check(observed("2", 10)), SESSION, "2");
    }

    @Test
    void 공시_없이_하루_늦게_조정됐으면_비율이_바뀐_첫_세션을_분할일로_본다() {
        assertUnknown(check(observed("2", 9, "1", 1)), SESSIONS.get(9), "2");
    }

    @Test
    void 병합_공시_누락도_찾는다() {
        assertUnknown(check(observed("0.5", 10)), SESSION, "0.5");
    }

    @Test
    void 해제한_분할로_설명되는_비율은_정상() {
        assertThat(check(observed("2", 10), split(SESSION, ONE_TO_TWO, StockSplitStatus.DISMISSED))).isEqualTo(NORMAL);
    }

    @Test
    void 해제한_분할이_시세에_없어도_정상() {
        assertThat(check(observed("1", 10), split(SESSION, ONE_TO_TWO, StockSplitStatus.DISMISSED))).isEqualTo(NORMAL);
    }

    @Test
    void 미래_분할은_아직_보지_않는다() {
        assertThat(check(observed("1", 10), split(SESSION.plusDays(3), "1", "2"))).isEqualTo(NORMAL);
    }

    @Test
    void 등록_비율과_다르면_관측_비율로_알린다() {
        assertUnknown(check(observed("3", 10), split(SESSION, "1", "2")), SESSION, "3");
    }

    @Test
    void 비율_미정_분할은_어떤_비율이든_설명한다() {
        assertThat(check(observed("2", 10), split(SESSION, null, StockSplitStatus.DETECTED))).isEqualTo(NORMAL);
        assertThat(check(observed("2", 10), split(SESSION, null, StockSplitStatus.DISMISSED))).isEqualTo(NORMAL);
    }

    @Test
    void 해제한_비율_미정_분할은_그_분할일의_일정한_비율만_설명한다() {
        StockSplit dismissed = split(SESSIONS.get(7), null, StockSplitStatus.DISMISSED);
        assertThat(check(observed("1.99961", 7, "1", 3), dismissed)).isEqualTo(NORMAL);
        assertUnknown(check(observed("2", 5, "1", 5), dismissed), SESSIONS.get(5), "2");  // 다른 날의 변화
        assertUnknown(check(observed("4", 7, "2", 3), dismissed), SESSION, "2");          // 그 뒤에 빠진 분할
    }

    @Test
    void 허용_오차는_1퍼센트다() {
        assertThat(check(observed("2.01", 10), split(SESSION, "1", "2"))).isEqualTo(NORMAL);
        assertThat(check(observed("2.019", 10), split(SESSION, "1", "2"))).isEqualTo(NORMAL);
        assertUnknown(check(observed("2.021", 10), split(SESSION, "1", "2")), SESSION, "2.021");
        assertThat(check(observed("1.009", 10))).isEqualTo(NORMAL);
        assertUnknown(check(observed("1.011", 10)), SESSION, "1.011");
    }

    @Test
    void 값이_없거나_겹치는_세션이_없으면_값_없음() {
        assertThat(check(new SplitProbe(new TreeMap<>(), new TreeMap<>()), split(SESSION, "1", "2"))).isEqualTo(new NoData());
        assertThat(check(new SplitProbe(new TreeMap<>(java.util.Map.of(SESSIONS.get(0), BigDecimal.ONE)),
                new TreeMap<>(java.util.Map.of(SESSIONS.get(1), BigDecimal.ONE))))).isEqualTo(new NoData());
    }

    // SESSIONS의 from번째부터만 겹치는 관측값(비율은 모두 같다)
    private static SplitProbe observedFrom(int from, String ratio) {
        SplitProbe full = observed(ratio, 10);
        return new SplitProbe(new TreeMap<>(full.raw().tailMap(SESSIONS.get(from), true)), full.split());
    }

    @Test
    void 최근_분할의_분할일_전_세션이_없으면_값_없음() {
        StockSplit recent = split(SESSIONS.get(5), "1", "2");
        assertThat(check(observedFrom(5, "1"), recent)).isEqualTo(new NoData());
        assertNotAdjusted(check(observedFrom(4, "1"), recent), SESSIONS.get(5), "2"); // 하나라도 있으면 판정한다
        assertThat(check(observedFrom(5, "1"), split(SESSIONS.get(5), ONE_TO_TWO, StockSplitStatus.DISMISSED))).isEqualTo(NORMAL);
    }

    @Test
    void 최근_10개_세션_밖의_분할은_분할일_전_세션이_없어도_판정한다() {
        StockSplit old = split(SESSIONS.getFirst(), "1", "2");
        assertThat(check(observed("1", 10), old)).isEqualTo(NORMAL);
        assertUnknown(check(observedFrom(2, "2"), old), SESSION, "2");
    }

    // ── 분할이 둘 이상인 구간 ──

    @Test
    void 분할이_둘이면_세션_뒤_분할들의_곱과_비교한다() {
        StockSplit first = split(SESSIONS.get(4), "1", "2");
        StockSplit second = split(SESSION, "1", "3");
        assertThat(check(observed("6", 4, "3", 6), first, second)).isEqualTo(NORMAL);
        // 두 번째만 조정 전
        assertNotAdjusted(check(observed("2", 4, "1", 6), first, second), SESSION, "3");
    }

    @Test
    void 두_분할이_모두_조정_전이면_반쪽_보정_대신_미확인으로_막는다() {
        Verdict verdict = check(observed("1", 10), split(SESSIONS.get(4), "1", "2"), split(SESSION, "1", "3"));
        assertUnknown(verdict, SESSIONS.get(4), "1");
    }

    @Test
    void 등록된_분할이_조정된_뒤_새로_빠진_분할은_새_비율만_알린다() {
        assertUnknown(check(observed("4", 7, "2", 3), split(SESSIONS.get(7), "1", "2")), SESSION, "2");
    }

    @Test
    void 해제한_분할_뒤에_빠진_분할은_새_분할일로_알린다() {
        assertUnknown(check(observed("4", 7, "2", 3), split(SESSIONS.get(7), ONE_TO_TWO, StockSplitStatus.DISMISSED)), SESSION, "2");
    }

    @Test
    void 비율_미정_분할이_다른_분할의_조정_지연을_가리지_않는다() {
        StockSplit late = split(SESSIONS.get(7), "1", "2");
        assertNotAdjusted(check(observed("1", 10), late, split(SESSION, null, StockSplitStatus.DISMISSED)), SESSIONS.get(7), "2");
        assertNotAdjusted(check(observed("1", 10), late, split(SESSION, null, StockSplitStatus.DETECTED)), SESSIONS.get(7), "2");
    }
}
