package com.kista.api.benchmark.adapter.in.web;

import com.kista.shared.support.FixedClockTestConfig;
import com.kista.shared.platform.time.DateRangePreset;
import org.springframework.context.annotation.Import;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import com.kista.shared.kernel.Currency;
import com.kista.api.benchmark.domain.model.*;
import com.kista.api.benchmark.application.service.BenchmarkService;
import com.kista.api.admin.application.port.output.AppErrorLogPort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@Import(FixedClockTestConfig.class)
@WebMvcTest(BenchmarkController.class)
@Execution(ExecutionMode.SAME_THREAD)
class BenchmarkControllerTest {

    @Autowired MockMvc mockMvc;
    @MockitoBean AppErrorLogPort appErrorLogPort;
    @MockitoBean BenchmarkService userStats;

    private static final UUID USER_ID = UUID.randomUUID();

    private static UsernamePasswordAuthenticationToken auth() {
        return new UsernamePasswordAuthenticationToken(USER_ID, null, List.of());
    }

    @Test
    void 아파트_벤치마크_비교를_기본값과_통화_기준으로_반환한다() throws Exception {
        when(userStats.getHousingBenchmarkComparison(
                USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD, "1100000000", null, null))
                .thenReturn(comparison(new CurrentExchangeRate(
                        new BigDecimal("1365.20"), Instant.parse("2026-07-19T01:30:00Z"), LocalDate.of(2026, 7, 17), "FRANKFURTER")));

        mockMvc.perform(get("/api/stats/housing-benchmark").with(authentication(auth())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.scope").value("PORTFOLIO"))
                .andExpect(jsonPath("$.benchmark.regionCode").value("1100000000"))
                .andExpect(jsonPath("$.period.pointCount").value(2))
                .andExpect(jsonPath("$.points[0].investmentIndex").value(100.0))
                .andExpect(jsonPath("$.points[1].benchmarkIndex").value(110.0))
                .andExpect(jsonPath("$.points[1].investmentPeriodReturn").value(0.1))
                .andExpect(jsonPath("$.summary.investmentCumulativeReturn").value(0.1))
                .andExpect(jsonPath("$.summary.excessReturn").value(0.0))
                .andExpect(jsonPath("$.quality.method").value("ESTIMATED_TIME_WEIGHTED_RETURN"))
                .andExpect(jsonPath("$.quality.investmentCurrency").value("USD"))
                .andExpect(jsonPath("$.quality.benchmarkCurrency").value("KRW"))
                .andExpect(jsonPath("$.quality.notice").value(
                        "전략 운용 기록 기반 근사치입니다. 투자 성과는 USD, 아파트 매매가격지수는 KRW 현지 통화 기준이며 현재 환율은 성과 계산에 반영하지 않습니다. "
                                + "벤치마크 시점은 KB Land 주간 조사일(매주 월요일) 기준입니다."))
                .andExpect(jsonPath("$.currentExchangeRate.midRate").value(1365.2))
                .andExpect(jsonPath("$.currentExchangeRate.fetchedAt").value("2026-07-19T01:30:00Z"))
                .andExpect(jsonPath("$.currentExchangeRate.rateDate").value("2026-07-17"))
                .andExpect(jsonPath("$.currentExchangeRate.source").value("FRANKFURTER"))
                .andExpect(jsonPath("$.emptyReason").doesNotExist());
    }

    @Test
    void 현재_환율이_없어도_명시적_null과_함께_200을_반환한다() throws Exception {
        when(userStats.getHousingBenchmarkComparison(
                USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD, "1100000000", null, null))
                .thenReturn(comparison(null));

        mockMvc.perform(get("/api/stats/housing-benchmark").with(authentication(auth())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.points[0].investmentIndex").value(100.0))
                .andExpect(jsonPath("$.currentExchangeRate").value(org.hamcrest.Matchers.nullValue()));
    }

    @Test
    void 전략_scope는_strategyId가_필수다() throws Exception {
        mockMvc.perform(get("/api/stats/housing-benchmark")
                        .param("scope", "STRATEGY")
                        .with(authentication(auth())))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(userStats);
    }

    @Test
    void regionCode가_공백이면_400을_반환한다() throws Exception {
        // 빈 문자열("")은 Spring이 @RequestParam defaultValue로 치환하므로 공백 문자열로 blank 가드를 검증한다
        mockMvc.perform(get("/api/stats/housing-benchmark")
                        .param("regionCode", " ")
                        .with(authentication(auth())))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(userStats);
    }

    @Test
    void 소유_전략과_기간_파라미터를_서비스에_전달한다() throws Exception {
        UUID strategyId = UUID.randomUUID();
        LocalDate from = LocalDate.of(2021, 7, 1);
        LocalDate to = LocalDate.of(2026, 7, 1);
        when(userStats.getHousingBenchmarkComparison(
                USER_ID, BenchmarkScope.STRATEGY, strategyId, Currency.USD, "2600000000", from, to))
                .thenReturn(comparison(null));

        mockMvc.perform(get("/api/stats/housing-benchmark")
                        .param("scope", "STRATEGY")
                        .param("strategyId", strategyId.toString())
                        .param("regionCode", "2600000000")
                        .param("from", from.toString())
                        .param("to", to.toString())
                        .with(authentication(auth())))
                .andExpect(status().isOk());

        verify(userStats).getHousingBenchmarkComparison(
                USER_ID, BenchmarkScope.STRATEGY, strategyId, Currency.USD, "2600000000", from, to);
    }

    @Test
    void currency_생략시_USD를_전달하고_지정하면_그대로_전달한다() throws Exception {
        when(userStats.getHousingBenchmarkComparison(
                USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD, "1100000000", null, null))
                .thenReturn(comparison(null));
        when(userStats.getHousingBenchmarkComparison(
                USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.KRW, "1100000000", null, null))
                .thenReturn(comparison(null));

        mockMvc.perform(get("/api/stats/housing-benchmark").with(authentication(auth())))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/stats/housing-benchmark").param("currency", "KRW").with(authentication(auth())))
                .andExpect(status().isOk());

        verify(userStats).getHousingBenchmarkComparison(
                USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD, "1100000000", null, null);
        verify(userStats).getHousingBenchmarkComparison(
                USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.KRW, "1100000000", null, null);
    }

    @Test
    void ETF_벤치마크_비교를_반환한다() throws Exception {
        when(userStats.getEtfBenchmarkComparison(
                USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD, EtfBenchmarkSymbol.QLD, null, null))
                .thenReturn(etfComparison());

        mockMvc.perform(get("/api/stats/housing-benchmark")
                        .param("benchmarkType", "ETF")
                        .param("symbol", "QLD")
                        .with(authentication(auth())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.benchmark.assetType").value("ETF"))
                .andExpect(jsonPath("$.benchmark.symbol").value("QLD"))
                .andExpect(jsonPath("$.benchmark.regionCode").doesNotExist())
                .andExpect(jsonPath("$.quality.benchmarkCurrency").value("USD"));
    }

    @Test
    void ETF_벤치마크_비교는_symbol이_없으면_400을_반환한다() throws Exception {
        mockMvc.perform(get("/api/stats/housing-benchmark")
                        .param("benchmarkType", "ETF")
                        .with(authentication(auth())))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(userStats);
    }

    @Test
    void benchmarkType_생략시_기존_HOUSING_동작을_그대로_따른다() throws Exception {
        when(userStats.getHousingBenchmarkComparison(
                USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD, "1100000000", null, null))
                .thenReturn(comparison(null));

        mockMvc.perform(get("/api/stats/housing-benchmark").with(authentication(auth())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.benchmark.assetType").value("HOUSING"));

        verify(userStats).getHousingBenchmarkComparison(
                USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD, "1100000000", null, null);
    }

    private static BenchmarkComparison etfComparison() {
        return new BenchmarkComparison(
                BenchmarkScope.PORTFOLIO,
                null,
                Currency.USD,
                new BenchmarkComparison.Benchmark(
                        BenchmarkAssetType.ETF, null, null, "QLD",
                        "QLD (ProShares Ultra QQQ (2x 레버리지))", LocalDate.of(2026, 7, 18)),
                new BenchmarkComparison.Period(
                        LocalDate.of(2026, 1, 1), LocalDate.of(2026, 2, 1), 2),
                new PerformanceComparisonSummary(
                        new BigDecimal("0.1000000000"), new BigDecimal("0.1000000000"),
                        BigDecimal.ZERO, new BigDecimal("2.1384283767"),
                        new BigDecimal("2.1384283767"), BigDecimal.ZERO, BigDecimal.ZERO),
                List.of(
                        new BenchmarkPoint(
                                LocalDate.of(2026, 1, 1), new BigDecimal("100.0000000000"),
                                new BigDecimal("100.0000000000"), null, null),
                        new BenchmarkPoint(
                                LocalDate.of(2026, 2, 1), new BigDecimal("110.0000000000"),
                                new BigDecimal("110.0000000000"), new BigDecimal("0.1000000000"),
                                new BigDecimal("0.1000000000"))),
                null,
                null);
    }

    @Test
    void 아파트_5분위_시계열을_반환한다() throws Exception {
        when(userStats.getHousingBenchmarkSeries(null, null, null)).thenReturn(List.of(
                new HousingBenchmarkPrice(
                        HousingBenchmarkPrice.SOURCE_KBLAND, HousingBenchmarkPrice.METRIC_APT_QTE_SALE_PRICE,
                        "1100000000", "서울", LocalDate.of(2026, 1, 1),
                        new BigDecimal("10"), new BigDecimal("20"), new BigDecimal("40"),
                        new BigDecimal("80"), new BigDecimal("160"), new BigDecimal("6.5"),
                        LocalDate.of(2026, 2, 15), Instant.parse("2026-02-16T00:00:00Z")),
                new HousingBenchmarkPrice(
                        HousingBenchmarkPrice.SOURCE_KBLAND, HousingBenchmarkPrice.METRIC_APT_QTE_SALE_PRICE,
                        "1100000000", "서울", LocalDate.of(2027, 1, 1),
                        new BigDecimal("20"), new BigDecimal("20"), new BigDecimal("40"),
                        new BigDecimal("80"), new BigDecimal("160"), new BigDecimal("6.5"),
                        LocalDate.of(2026, 2, 15), Instant.parse("2026-02-16T00:00:00Z"))));

        mockMvc.perform(get("/api/stats/housing-benchmark/series").with(authentication(auth())))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=3600, public"))
                .andExpect(jsonPath("$.points[0].baseMonth").value("2026-01-01"))
                .andExpect(jsonPath("$.points[0].firstQuintilePrice").value(10))
                .andExpect(jsonPath("$.points[0].fifthQuintilePrice").value(160))
                .andExpect(jsonPath("$.quintileCagr.firstQuintile").value(1.0))
                .andExpect(jsonPath("$.quintileCagr.secondQuintile").value(0.0))
                .andExpect(jsonPath("$.sourceUpdatedDate").value("2026-02-15"));
    }

    @Test
    void 시계열_역전된_기간은_400을_반환한다() throws Exception {
        mockMvc.perform(get("/api/stats/housing-benchmark/series")
                        .param("from", "2026-07-01").param("to", "2026-01-01")
                        .with(authentication(auth())))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(userStats);
    }

    @Test
    void 시계열_조회는_regionCode_파라미터를_서비스에_전달한다() throws Exception {
        when(userStats.getHousingBenchmarkSeries(null, null, "0000000000")).thenReturn(List.of());

        mockMvc.perform(get("/api/stats/housing-benchmark/series")
                        .param("regionCode", "0000000000")
                        .with(authentication(auth())))
                .andExpect(status().isOk());

        verify(userStats).getHousingBenchmarkSeries(null, null, "0000000000");
    }

    @Test
    void 지역_카탈로그를_반환한다() throws Exception {
        when(userStats.getHousingBenchmarkRegions()).thenReturn(List.of(
                new HousingBenchmarkRegion("1100000000", "서울"),
                new HousingBenchmarkRegion("2600000000", "부산")));

        mockMvc.perform(get("/api/stats/housing-benchmark/regions").with(authentication(auth())))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=3600, public"))
                .andExpect(jsonPath("$.regions[0].code").value("1100000000"))
                .andExpect(jsonPath("$.regions[0].name").value("서울"))
                .andExpect(jsonPath("$.regions[1].code").value("2600000000"))
                .andExpect(jsonPath("$.regions[1].name").value("부산"));
    }

    @Test
    void 아파트_매매가격지수_시계열을_반환한다() throws Exception {
        when(userStats.getHousingPriceIndexSeries(null, null, null)).thenReturn(List.of(
                new HousingPriceIndex(
                        HousingPriceIndex.SOURCE_KBLAND, HousingPriceIndex.METRIC_WEEKLY_APT_SALE_PRICE_INDEX,
                        "1100000000", "서울", LocalDate.of(2026, 1, 5), new BigDecimal("100.5"),
                        LocalDate.of(2026, 2, 15), Instant.parse("2026-02-16T00:00:00Z")),
                new HousingPriceIndex(
                        HousingPriceIndex.SOURCE_KBLAND, HousingPriceIndex.METRIC_WEEKLY_APT_SALE_PRICE_INDEX,
                        "1100000000", "서울", LocalDate.of(2027, 1, 5), new BigDecimal("110.55"),
                        LocalDate.of(2026, 2, 15), Instant.parse("2026-02-16T00:00:00Z"))));

        mockMvc.perform(get("/api/stats/housing-benchmark/index-series").with(authentication(auth())))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=3600, public"))
                .andExpect(jsonPath("$.points[0].baseDate").value("2026-01-05"))
                .andExpect(jsonPath("$.points[0].indexValue").value(100.5))
                .andExpect(jsonPath("$.cagr").value(org.hamcrest.Matchers.closeTo(0.1, 0.001)))
                .andExpect(jsonPath("$.sourceUpdatedDate").value("2026-02-15"));
    }

    @Test
    void 매매가격지수_시계열_역전된_기간은_400을_반환한다() throws Exception {
        mockMvc.perform(get("/api/stats/housing-benchmark/index-series")
                        .param("from", "2026-07-01").param("to", "2026-01-01")
                        .with(authentication(auth())))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(userStats);
    }

    @Test
    void 매매가격지수_시계열_조회는_regionCode_파라미터를_서비스에_전달한다() throws Exception {
        when(userStats.getHousingPriceIndexSeries(null, null, "0000000000")).thenReturn(List.of());

        mockMvc.perform(get("/api/stats/housing-benchmark/index-series")
                        .param("regionCode", "0000000000")
                        .with(authentication(auth())))
                .andExpect(status().isOk());

        verify(userStats).getHousingPriceIndexSeries(null, null, "0000000000");
    }

    @Test
    void ETF_가격_시계열을_반환한다() throws Exception {
        when(userStats.getEtfPriceSeries(null, null, EtfBenchmarkSymbol.SPY)).thenReturn(List.of(
                new IndexPrice("SPY", LocalDate.of(2026, 1, 30), new BigDecimal("400.00")),
                new IndexPrice("SPY", LocalDate.of(2027, 1, 30), new BigDecimal("440.00"))));

        mockMvc.perform(get("/api/stats/housing-benchmark/etf-series")
                        .param("symbol", "SPY")
                        .with(authentication(auth())))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "max-age=3600, public"))
                .andExpect(jsonPath("$.points[0].tradeDate").value("2026-01-30"))
                .andExpect(jsonPath("$.points[0].close").value(400.00))
                .andExpect(jsonPath("$.cagr").value(org.hamcrest.Matchers.closeTo(0.1, 0.001)));
    }

    @Test
    void ETF_가격_시계열은_symbol이_없으면_400을_반환한다() throws Exception {
        mockMvc.perform(get("/api/stats/housing-benchmark/etf-series").with(authentication(auth())))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(userStats);
    }

    @Test
    void ETF_가격_시계열_역전된_기간은_400을_반환한다() throws Exception {
        mockMvc.perform(get("/api/stats/housing-benchmark/etf-series")
                        .param("symbol", "SPY")
                        .param("from", "2026-07-01").param("to", "2026-01-01")
                        .with(authentication(auth())))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(userStats);
    }

    private static BenchmarkComparison comparison(CurrentExchangeRate currentExchangeRate) {
        return new BenchmarkComparison(
                BenchmarkScope.PORTFOLIO,
                null,
                Currency.USD,
                new BenchmarkComparison.Benchmark(
                        BenchmarkAssetType.HOUSING, "1100000000", "서울", null,
                        "서울 아파트 매매가격지수", LocalDate.of(2026, 6, 15)),
                new BenchmarkComparison.Period(
                        LocalDate.of(2026, 1, 1), LocalDate.of(2026, 2, 1), 2),
                new PerformanceComparisonSummary(
                        new BigDecimal("0.1000000000"), new BigDecimal("0.1000000000"),
                        BigDecimal.ZERO, new BigDecimal("2.1384283767"),
                        new BigDecimal("2.1384283767"), BigDecimal.ZERO, BigDecimal.ZERO),
                List.of(
                        new BenchmarkPoint(
                                LocalDate.of(2026, 1, 1), new BigDecimal("100.0000000000"),
                                new BigDecimal("100.0000000000"), null, null),
                        new BenchmarkPoint(
                                LocalDate.of(2026, 2, 1), new BigDecimal("110.0000000000"),
                                new BigDecimal("110.0000000000"), new BigDecimal("0.1000000000"),
                                new BigDecimal("0.1000000000"))),
                currentExchangeRate,
                null);
    }

    @Test
    void housingBenchmark_range는_고정_Clock_기준_from과_to_null을_서비스로_넘긴다() throws Exception {
        when(userStats.getHousingBenchmarkComparison(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(comparison(null));
        mockMvc.perform(get("/api/stats/housing-benchmark").param("range", "LAST_7_DAYS")
                        .with(authentication(auth())))
                .andExpect(status().isOk());
        verify(userStats).getHousingBenchmarkComparison(any(), any(), any(), any(), any(), eq(DateRangePreset.LAST_7_DAYS.startDate(LocalDate.now(FixedClockTestConfig.FIXED))), isNull());
    }

    @Test
    void housingBenchmark_range와_from을_함께_주면_400() throws Exception {
        mockMvc.perform(get("/api/stats/housing-benchmark").param("range", "LAST_7_DAYS").param("from", "2026-01-01")
                        .with(authentication(auth())))
                .andExpect(status().isBadRequest());
    }

    @Test
    void housingBenchmark_from_to는_그대로_서비스로_넘긴다() throws Exception {
        when(userStats.getHousingBenchmarkComparison(any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(comparison(null));
        mockMvc.perform(get("/api/stats/housing-benchmark").param("from", "2026-01-01").param("to", "2026-01-31")
                        .with(authentication(auth())))
                .andExpect(status().isOk());
        verify(userStats).getHousingBenchmarkComparison(any(), any(), any(), any(), any(), eq(LocalDate.of(2026, 1, 1)), eq(LocalDate.of(2026, 1, 31)));
    }

    @Test
    void housingSeries_range는_고정_Clock_기준_from과_to_null을_서비스로_넘긴다() throws Exception {
        when(userStats.getHousingBenchmarkSeries(any(), any(), any())).thenReturn(List.of());
        mockMvc.perform(get("/api/stats/housing-benchmark/series").param("range", "LAST_7_DAYS")
                        .with(authentication(auth())))
                .andExpect(status().isOk());
        verify(userStats).getHousingBenchmarkSeries(eq(DateRangePreset.LAST_7_DAYS.startDate(LocalDate.now(FixedClockTestConfig.FIXED))), isNull(), isNull());
    }

    @Test
    void housingSeries_range와_from을_함께_주면_400() throws Exception {
        mockMvc.perform(get("/api/stats/housing-benchmark/series").param("range", "LAST_7_DAYS").param("from", "2026-01-01")
                        .with(authentication(auth())))
                .andExpect(status().isBadRequest());
    }

    @Test
    void housingSeries_from_to는_그대로_서비스로_넘긴다() throws Exception {
        when(userStats.getHousingBenchmarkSeries(any(), any(), any())).thenReturn(List.of());
        mockMvc.perform(get("/api/stats/housing-benchmark/series").param("from", "2026-01-01").param("to", "2026-01-31")
                        .with(authentication(auth())))
                .andExpect(status().isOk());
        verify(userStats).getHousingBenchmarkSeries(eq(LocalDate.of(2026, 1, 1)), eq(LocalDate.of(2026, 1, 31)), isNull());
    }

    @Test
    void housingIndexSeries_range는_고정_Clock_기준_from과_to_null을_서비스로_넘긴다() throws Exception {
        when(userStats.getHousingPriceIndexSeries(any(), any(), any())).thenReturn(List.of());
        mockMvc.perform(get("/api/stats/housing-benchmark/index-series").param("range", "LAST_7_DAYS")
                        .with(authentication(auth())))
                .andExpect(status().isOk());
        verify(userStats).getHousingPriceIndexSeries(eq(DateRangePreset.LAST_7_DAYS.startDate(LocalDate.now(FixedClockTestConfig.FIXED))), isNull(), isNull());
    }

    @Test
    void housingIndexSeries_range와_from을_함께_주면_400() throws Exception {
        mockMvc.perform(get("/api/stats/housing-benchmark/index-series").param("range", "LAST_7_DAYS").param("from", "2026-01-01")
                        .with(authentication(auth())))
                .andExpect(status().isBadRequest());
    }

    @Test
    void housingIndexSeries_from_to는_그대로_서비스로_넘긴다() throws Exception {
        when(userStats.getHousingPriceIndexSeries(any(), any(), any())).thenReturn(List.of());
        mockMvc.perform(get("/api/stats/housing-benchmark/index-series").param("from", "2026-01-01").param("to", "2026-01-31")
                        .with(authentication(auth())))
                .andExpect(status().isOk());
        verify(userStats).getHousingPriceIndexSeries(eq(LocalDate.of(2026, 1, 1)), eq(LocalDate.of(2026, 1, 31)), isNull());
    }

    @Test
    void etfSeries_range는_고정_Clock_기준_from과_to_null을_서비스로_넘긴다() throws Exception {
        when(userStats.getEtfPriceSeries(any(), any(), any())).thenReturn(List.of());
        mockMvc.perform(get("/api/stats/housing-benchmark/etf-series").param("symbol", "SPY").param("range", "LAST_7_DAYS")
                        .with(authentication(auth())))
                .andExpect(status().isOk());
        verify(userStats).getEtfPriceSeries(eq(DateRangePreset.LAST_7_DAYS.startDate(LocalDate.now(FixedClockTestConfig.FIXED))), isNull(), eq(EtfBenchmarkSymbol.SPY));
    }

    @Test
    void etfSeries_range와_from을_함께_주면_400() throws Exception {
        mockMvc.perform(get("/api/stats/housing-benchmark/etf-series").param("symbol", "SPY").param("range", "LAST_7_DAYS").param("from", "2026-01-01")
                        .with(authentication(auth())))
                .andExpect(status().isBadRequest());
    }

    @Test
    void etfSeries_from_to는_그대로_서비스로_넘긴다() throws Exception {
        when(userStats.getEtfPriceSeries(any(), any(), any())).thenReturn(List.of());
        mockMvc.perform(get("/api/stats/housing-benchmark/etf-series").param("symbol", "SPY").param("from", "2026-01-01").param("to", "2026-01-31")
                        .with(authentication(auth())))
                .andExpect(status().isOk());
        verify(userStats).getEtfPriceSeries(eq(LocalDate.of(2026, 1, 1)), eq(LocalDate.of(2026, 1, 31)), eq(EtfBenchmarkSymbol.SPY));
    }
}
