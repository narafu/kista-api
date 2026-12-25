package com.kista.api.benchmark.application.service;

import com.kista.shared.kernel.Currency;
import com.kista.api.benchmark.domain.model.BenchmarkAssetType;
import com.kista.api.benchmark.domain.model.BenchmarkScope;
import com.kista.api.benchmark.domain.model.BenchmarkComparison;
import com.kista.api.benchmark.domain.model.BenchmarkEmptyReason;
import com.kista.api.benchmark.domain.model.InvestmentPoint;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.assertj.core.api.Assertions.assertThat;

class BenchmarkComparisonBuilderTest {

    private final BenchmarkComparisonBuilder builder = new BenchmarkComparisonBuilder();

    private static final BenchmarkComparison.Benchmark BENCHMARK = new BenchmarkComparison.Benchmark(
            BenchmarkAssetType.HOUSING, "1100000000", "서울", null, "서울 아파트 매매가격지수", null);

    private static InvestmentPoint point(LocalDate date, String indexUsd) {
        return new InvestmentPoint(date, new BigDecimal(indexUsd), null);
    }

    private static Map<LocalDate, BigDecimal> prices(LocalDate d1, String v1, LocalDate d2, String v2) {
        Map<LocalDate, BigDecimal> map = new TreeMap<>();
        map.put(d1, new BigDecimal(v1));
        map.put(d2, new BigDecimal(v2));
        return map;
    }

    @Test
    void 결측_주가_있어도_인접_공통_포인트마다_수익률을_계산한다() {
        // 1/5 -> 2/16 (결측 주 존재, 정확히 1개월 뒤가 아님)까지도 항상 수익률이 나와야 한다
        LocalDate d1 = LocalDate.of(2026, 1, 5);
        LocalDate d2 = LocalDate.of(2026, 2, 16);
        List<InvestmentPoint> investmentPoints = List.of(point(d1, "100"), point(d2, "110"));
        Map<LocalDate, BigDecimal> benchmarkPrices = prices(d1, "100", d2, "121");

        BenchmarkComparison result = builder.build(
                BenchmarkScope.PORTFOLIO, null, Currency.USD, BENCHMARK, investmentPoints, benchmarkPrices);

        assertThat(result.points().getLast().investmentPeriodReturn()).isEqualByComparingTo("0.1");
        assertThat(result.points().getLast().benchmarkPeriodReturn()).isEqualByComparingTo("0.21");
    }

    @Test
    void 삼주_구간에서는_예외_없이_결과를_반환한다() {
        // 과거 MONTHS.between==0으로 Infinity 예외가 나던 케이스의 회귀 방지
        LocalDate d1 = LocalDate.of(2026, 1, 5);
        LocalDate d2 = LocalDate.of(2026, 1, 26);
        List<InvestmentPoint> investmentPoints = List.of(point(d1, "100"), point(d2, "101"));
        Map<LocalDate, BigDecimal> benchmarkPrices = prices(d1, "100", d2, "102");

        BenchmarkComparison result = builder.build(
                BenchmarkScope.PORTFOLIO, null, Currency.USD, BENCHMARK, investmentPoints, benchmarkPrices);

        assertThat(result.emptyReason()).isNull();
        assertThat(result.summary()).isNotNull();
    }

    @Test
    void 긴_구간에서는_연환산_수익률을_계산한다() {
        // 365일(>= 365일) 구간
        LocalDate d1 = LocalDate.of(2026, 1, 5);
        LocalDate d2 = LocalDate.of(2027, 1, 5);
        List<InvestmentPoint> investmentPoints = List.of(point(d1, "100"), point(d2, "184.2"));
        Map<LocalDate, BigDecimal> benchmarkPrices = prices(d1, "100", d2, "400");

        BenchmarkComparison result = builder.build(
                BenchmarkScope.PORTFOLIO, null, Currency.USD, BENCHMARK, investmentPoints, benchmarkPrices);

        assertThat(result.summary().investmentAnnualizedReturn()).isCloseTo(
                BigDecimal.valueOf(Math.pow(1.842, 365.0 / 365.0) - 1.0),
                org.assertj.core.data.Offset.offset(new BigDecimal("0.000000001")));
        assertThat(result.summary().benchmarkAnnualizedReturn()).isEqualByComparingTo("3");
    }

    @Test
    void 투자와_벤치마크의_최대낙폭을_각각_고점_대비로_계산한다() {
        LocalDate d1 = LocalDate.of(2026, 1, 5);
        LocalDate d2 = LocalDate.of(2026, 1, 19);
        LocalDate d3 = LocalDate.of(2026, 2, 2);
        Map<LocalDate, BigDecimal> benchmarkPrices = prices(d1, "100", d2, "90");
        benchmarkPrices.put(d3, new BigDecimal("135"));

        BenchmarkComparison result = builder.build(
                BenchmarkScope.PORTFOLIO, null, Currency.USD, BENCHMARK,
                List.of(point(d1, "100"), point(d2, "80"), point(d3, "120")), benchmarkPrices);

        assertThat(result.summary().investmentMaxDrawdown()).isEqualByComparingTo("-0.2");
        assertThat(result.summary().benchmarkMaxDrawdown()).isEqualByComparingTo("-0.1");
    }

    @Test
    void 일년_미만_구간은_90일을_넘어도_연환산_수익률을_null로_억제한다() {
        // 119일 구간 — 백테스트 CAGR과 같은 365일 하한
        LocalDate d1 = LocalDate.of(2026, 1, 5);
        LocalDate d2 = LocalDate.of(2026, 5, 4);
        BenchmarkComparison result = builder.build(
                BenchmarkScope.PORTFOLIO, null, Currency.USD, BENCHMARK,
                List.of(point(d1, "100"), point(d2, "184.2")), prices(d1, "100", d2, "400"));

        assertThat(result.summary().investmentAnnualizedReturn()).isNull();
        assertThat(result.summary().benchmarkAnnualizedReturn()).isNull();
    }

    @Test
    void 원본_투자_데이터가_있으면_비교_포인트가_비어도_겹침_부족이다() {
        BenchmarkComparison result = builder.build(
                BenchmarkScope.PORTFOLIO, null, Currency.USD, BENCHMARK, true, List.of(), Map.of());

        assertThat(result.emptyReason()).isEqualTo(BenchmarkEmptyReason.INSUFFICIENT_OVERLAP);
    }

    @Test
    void 빈_결과도_투자_통화를_싣는다() {
        BenchmarkComparison noData = builder.build(
                BenchmarkScope.PORTFOLIO, null, Currency.KRW, BENCHMARK, List.of(), Map.of());
        LocalDate d1 = LocalDate.of(2026, 1, 5);
        BenchmarkComparison insufficient = builder.build(
                BenchmarkScope.PORTFOLIO, null, Currency.KRW, BENCHMARK, List.of(point(d1, "100")), prices(d1, "100", d1, "100"));

        assertThat(noData.emptyReason()).isEqualTo(BenchmarkEmptyReason.NO_INVESTMENT_DATA);
        assertThat(noData.investmentCurrency()).isEqualTo(Currency.KRW);
        assertThat(insufficient.emptyReason()).isEqualTo(BenchmarkEmptyReason.INSUFFICIENT_OVERLAP);
        assertThat(insufficient.investmentCurrency()).isEqualTo(Currency.KRW);
    }

    @Test
    void 투자_지수가_0인_날은_공통_시점에서_빠지고_나머지로_비교한다() {
        LocalDate d1 = LocalDate.of(2026, 1, 5), d2 = d1.plusDays(7), d3 = d1.plusDays(14);
        List<InvestmentPoint> investmentPoints = List.of(point(d1, "0"), point(d2, "100"), point(d3, "110"));
        Map<LocalDate, BigDecimal> benchmarkPrices = new TreeMap<>(Map.of(
                d1, new BigDecimal("100"), d2, new BigDecimal("100"), d3, new BigDecimal("105")));

        BenchmarkComparison result = builder.build(
                BenchmarkScope.PORTFOLIO, null, Currency.USD, BENCHMARK, investmentPoints, benchmarkPrices);

        assertThat(result.emptyReason()).isNull();
        assertThat(result.points()).extracting(p -> p.baseDate()).containsExactly(d2, d3);
        assertThat(result.summary().investmentCumulativeReturn()).isEqualByComparingTo("0.1");
    }

    @Test
    void 최근_1년_프리셋처럼_364일이면_연환산은_null이다() {
        LocalDate today = LocalDate.of(2026, 12, 20);
        LocalDate from = com.kista.shared.platform.time.DateRangePreset.LAST_1_YEAR.startDate(today); // 2025-12-21
        List<InvestmentPoint> investmentPoints = List.of(point(from, "100"), point(today, "120"));

        BenchmarkComparison result = builder.build(BenchmarkScope.PORTFOLIO, null, Currency.USD, BENCHMARK,
                investmentPoints, prices(from, "100", today, "110"));

        assertThat(result.summary().investmentAnnualizedReturn()).isNull();
        assertThat(result.summary().benchmarkAnnualizedReturn()).isNull();
        assertThat(result.summary().investmentCumulativeReturn()).isEqualByComparingTo("0.2");
    }
}
