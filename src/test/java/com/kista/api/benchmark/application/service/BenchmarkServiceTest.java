package com.kista.api.benchmark.application.service;

import org.junit.jupiter.api.BeforeEach;
import com.kista.shared.support.FixedClockTestConfig;
import com.kista.api.benchmark.domain.model.*;
import com.kista.api.benchmark.application.port.output.*;
import com.kista.tradingcore.stats.application.service.InvestmentPointsQueryService;
import com.kista.tradingcore.stats.domain.model.InvestmentPointsResult;
import com.kista.tradingcore.stats.domain.model.InvestmentPointsScope;
import com.kista.tradingcore.broker.adapter.out.marketdata.FrankfurterExchangeRateClient;
import com.kista.tradingcore.broker.domain.model.ReferenceExchangeRate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.StrategyTicker;

// BenchmarkService는 accountPort/strategyPort/strategyCyclePort/cyclePositionPort를 직접
// 호출하지 않고 InvestmentPointsQueryService(trading-core 직접 호출)로부터 InvestmentPoint 시리즈를 받는다. 소유권 검증·
// MOCK 계좌 필터링·InvestmentIndexCalculator 배선 등은 trading-core의 InvestmentPointsQueryService로
// 이전됐고 그쪽 테스트(InvestmentPointsQueryServiceTest)가 커버한다 — 여기서는 BenchmarkService 자신의
// 책임(KB 조사일 as-of 스냅, ETF 거래일 보정, 캐시+환율 후결합, 검증 fast-fail)만 검증한다.
@ExtendWith(MockitoExtension.class)
class BenchmarkServiceTest {

    @Mock InvestmentPointsQueryService investmentPointsQueryService;
    @Mock HousingBenchmarkPricePort housingBenchmarkPricePort;
    @Mock HousingPriceIndexPort housingPriceIndexPort;
    @Mock FrankfurterExchangeRateClient exchangeRateClient;
    @Mock IndexPricePort indexPricePort;
    BenchmarkService statsService;

    @BeforeEach
    void setUp() {
        statsService = new BenchmarkService(investmentPointsQueryService, housingBenchmarkPricePort, housingPriceIndexPort,
                exchangeRateClient, indexPricePort, FixedClockTestConfig.FIXED);
    }

    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID STRATEGY_ID = UUID.randomUUID();
    private static final LocalDate FROM = LocalDate.of(2026, 1, 1);
    private static final LocalDate TO = LocalDate.of(2026, 2, 28);

    private static final StrategyRef STRATEGY = new StrategyRef(
            STRATEGY_ID, StrategyType.INFINITE, StrategyTicker.SOXL, Currency.USD);

    private static ReferenceExchangeRate rate(String value) {
        return new ReferenceExchangeRate(new BigDecimal(value), LocalDate.of(2026, 2, 20), "FRANKFURTER");
    }

    private static InvestmentPoint point(String date, String index) {
        return new InvestmentPoint(LocalDate.parse(date), new BigDecimal(index), null);
    }

    // benchmark 모델로 쓴 시리즈를 trading-core 조회 결과로 되돌려 서비스 스텁에 쓴다(전략은 id/type/ticker만 채운다)
    private static InvestmentPointsResult result(
            List<InvestmentPoint> points, LocalDate from, LocalDate to, StrategyRef strategy, Currency currency) {
        return new InvestmentPointsResult(
                points.stream().map(p -> new com.kista.tradingcore.stats.domain.model.InvestmentPoint(
                        p.baseDate(), p.investmentIndex(), p.periodReturn())).toList(),
                from, to,
                strategy == null ? null : aStrategy()
                        .id(strategy.id())
                        .accountId(null)
                        .type(strategy.type())
                        .status(null)
                        .ticker(strategy.ticker())
                        .cycleSeedType(null)
                        .build(),
                currency);
    }

    private void stubPortfolioWeekly(List<InvestmentPoint> points, LocalDate from, LocalDate to) {
        when(investmentPointsQueryService.fetch(eq(USER_ID), eq(InvestmentPointsScope.PORTFOLIO), isNull(),
                any(), any(), any()))
                .thenReturn(result(points, from, to, null, Currency.USD));
    }

    private void stubStrategyWeekly(List<InvestmentPoint> points, LocalDate from, LocalDate to) {
        when(investmentPointsQueryService.fetch(eq(USER_ID), eq(InvestmentPointsScope.STRATEGY), eq(STRATEGY_ID),
                any(), any(), any()))
                .thenReturn(result(points, from, to, STRATEGY, Currency.USD));
    }

    // 첫 KB 조사일(01-05)~마지막(02-23)까지 이어지는 단순 포트폴리오 투자 시리즈 + KB 지수 스텁
    private void stubWeeklyPortfolioComparison(String startValue, String endValue) {
        stubPortfolioWeekly(List.of(
                point("2026-01-05", startValue),
                point("2026-02-23", endValue)), LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 23));
        when(housingPriceIndexPort.findByMetricCodeAndRegionCodeAndBaseDateBetween(
                anyString(), anyString(), any(), any())).thenReturn(weeklyIndices());
    }

    private static HousingBenchmarkPrice benchmarkPrice(
            LocalDate month, String first, String second, String third, String fourth, String fifth) {
        return new HousingBenchmarkPrice(
                HousingBenchmarkPrice.SOURCE_KBLAND,
                HousingBenchmarkPrice.METRIC_APT_QTE_SALE_PRICE,
                "1100000000", "서울", month,
                new BigDecimal(first), new BigDecimal(second), new BigDecimal(third),
                new BigDecimal(fourth), new BigDecimal(fifth), new BigDecimal("6.5"),
                LocalDate.of(2026, 2, 15), java.time.Instant.parse("2026-02-16T00:00:00Z"));
    }

    private static List<HousingBenchmarkPrice> benchmarkPrices() {
        return List.of(
                benchmarkPrice(FROM, "10", "20", "40", "80", "160"),
                benchmarkPrice(LocalDate.of(2026, 2, 1), "20", "60", "160", "400", "960"));
    }

    private static HousingPriceIndex weeklyIndex(LocalDate baseDate, String value) {
        return new HousingPriceIndex(
                HousingPriceIndex.SOURCE_KBLAND, HousingPriceIndex.METRIC_WEEKLY_APT_SALE_PRICE_INDEX,
                "1100000000", "서울", baseDate, new BigDecimal(value),
                LocalDate.of(2026, 2, 15), java.time.Instant.parse("2026-02-16T00:00:00Z"));
    }

    private static List<HousingPriceIndex> weeklyIndices() {
        return List.of(
                weeklyIndex(LocalDate.of(2026, 1, 5), "100"),
                weeklyIndex(LocalDate.of(2026, 2, 23), "400"));
    }

    @Test
    void 포트폴리오와_아파트_지수를_첫_KB_조사일_100으로_비교한다() {
        stubPortfolioWeekly(List.of(
                point("2026-01-05", "100.00"),
                point("2026-02-23", "184.20")), LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 23));
        when(housingPriceIndexPort.findByMetricCodeAndRegionCodeAndBaseDateBetween(
                anyString(), anyString(), any(), any())).thenReturn(List.of(
                weeklyIndex(LocalDate.of(2026, 1, 5), "100"),
                weeklyIndex(LocalDate.of(2026, 2, 23), "400")));
        when(exchangeRateClient.usdKrw()).thenReturn(rate("1365.20"));

        BenchmarkComparison result = statsService.getHousingBenchmarkComparison(
                USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD, "1100000000",
                LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 23));

        assertThat(result.scope()).isEqualTo(BenchmarkScope.PORTFOLIO);
        assertThat(result.strategy()).isNull();
        assertThat(result.benchmark().regionCode()).isEqualTo("1100000000");
        assertThat(result.benchmark().regionName()).isEqualTo("서울");
        assertThat(result.benchmark().label()).isEqualTo("서울 아파트 매매가격지수");
        assertThat(result.points()).hasSize(2);
        assertThat(result.points().getFirst().investmentIndex()).isEqualByComparingTo("100.0");
        assertThat(result.points().getFirst().benchmarkIndex()).isEqualByComparingTo("100.0");
        assertThat(result.points().getLast().investmentIndex()).isEqualByComparingTo("184.2");
        assertThat(result.points().getLast().benchmarkIndex()).isEqualByComparingTo("400.0");
        assertThat(result.summary().investmentCumulativeReturn()).isEqualByComparingTo("0.842");
        assertThat(result.summary().benchmarkCumulativeReturn()).isEqualByComparingTo("3.0");
        assertThat(result.summary().excessReturn()).isEqualByComparingTo("-2.158");
        // 49일 구간(< 90일)이라 연환산 수익률은 억제된다
        assertThat(result.summary().investmentAnnualizedReturn()).isNull();
        assertThat(result.summary().benchmarkAnnualizedReturn()).isNull();
        assertThat(result.currentExchangeRate().midRate()).isEqualByComparingTo("1365.20");
        assertThat(result.currentExchangeRate().source()).isEqualTo("FRANKFURTER");
        assertThat(result.currentExchangeRate().rateDate()).isEqualTo(LocalDate.of(2026, 2, 20));
        assertThat(result.currentExchangeRate().fetchedAt()).isNotNull();
        assertThat(result.emptyReason()).isNull();

        verify(housingPriceIndexPort).findByMetricCodeAndRegionCodeAndBaseDateBetween(
                HousingPriceIndex.METRIC_WEEKLY_APT_SALE_PRICE_INDEX,
                "1100000000", LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 23));
        verify(exchangeRateClient, times(1)).usdKrw();
    }

    @Test
    void 구간이_365일_이상이면_연환산_수익률을_계산한다() {
        stubPortfolioWeekly(List.of(
                point("2026-01-05", "100.00"),
                point("2027-01-05", "184.20")), LocalDate.of(2026, 1, 5), LocalDate.of(2027, 1, 5));
        when(housingPriceIndexPort.findByMetricCodeAndRegionCodeAndBaseDateBetween(
                anyString(), anyString(), any(), any())).thenReturn(List.of(
                weeklyIndex(LocalDate.of(2026, 1, 5), "100"),
                weeklyIndex(LocalDate.of(2027, 1, 5), "400")));
        when(exchangeRateClient.usdKrw()).thenReturn(rate("1365.20"));

        BenchmarkComparison result = statsService.getHousingBenchmarkComparison(
                USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD, "1100000000",
                LocalDate.of(2026, 1, 5), LocalDate.of(2027, 1, 5));

        assertThat(result.summary().investmentAnnualizedReturn()).isCloseTo(
                BigDecimal.valueOf(Math.pow(1.842, 365.0 / 365.0) - 1.0),
                org.assertj.core.data.Offset.offset(new BigDecimal("0.000000001")));
        assertThat(result.summary().benchmarkAnnualizedReturn()).isCloseTo(
                BigDecimal.valueOf(Math.pow(4.0, 365.0 / 365.0) - 1.0),
                org.assertj.core.data.Offset.offset(new BigDecimal("0.000000001")));
    }

    @Test
    void KB_결측_주가_있어도_구간_수익률이_비지_않는다() {
        stubPortfolioWeekly(List.of(
                point("2026-01-05", "100.00"),
                point("2026-02-16", "110.00")), LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 16));
        // 2026-01-12 조사 주가 KB 결측으로 비어 있어 1/5 -> 2/16으로 3주 이상 건너뛴다
        when(housingPriceIndexPort.findByMetricCodeAndRegionCodeAndBaseDateBetween(
                anyString(), anyString(), any(), any())).thenReturn(List.of(
                weeklyIndex(LocalDate.of(2026, 1, 5), "100"),
                weeklyIndex(LocalDate.of(2026, 2, 16), "121")));

        BenchmarkComparison result = statsService.getHousingBenchmarkComparison(
                USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD, "1100000000",
                LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 16));

        assertThat(result.points()).extracting(BenchmarkPoint::baseDate)
                .containsExactly(LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 16));
        // 결측 주와 무관하게 인접 공통 포인트끼리 항상 수익률을 계산한다
        assertThat(result.points().getLast().investmentPeriodReturn()).isEqualByComparingTo("0.1");
        assertThat(result.points().getLast().benchmarkPeriodReturn()).isEqualByComparingTo("0.21");
        assertThat(result.summary().investmentCumulativeReturn()).isEqualByComparingTo("0.1");
        assertThat(result.summary().benchmarkCumulativeReturn()).isEqualByComparingTo("0.21");
    }

    @Test
    void 조사일과_정확히_일치하지_않는_투자_스냅샷은_직전_값으로_carry_back된다() {
        // 투자 시리즈는 01-09(100)와 01-13(110) 두 시점만 있다 — 01-12는 트레이딩 측
        // InvestmentIndexCalculator가 평가 불가능(closingPrice 없음)으로 판단해 시리즈에서 빠진
        // 상태를 그대로 반영한다. KB 조사일 01-12는 investmentByDate에 정확히 일치하는 키가
        // 없어 floorEntry의 진짜 carry-back 경로(직전 01-09의 값)를 타게 된다.
        stubPortfolioWeekly(List.of(
                point("2026-01-09", "100.00"),
                point("2026-01-13", "110.00")), LocalDate.of(2026, 1, 9), LocalDate.of(2026, 1, 13));
        // KB 조사일은 01-09/01-12/01-13 — 01-12는 두 투자 스냅샷 사이에 끼어 정확히 일치하지 않는다
        when(housingPriceIndexPort.findByMetricCodeAndRegionCodeAndBaseDateBetween(
                anyString(), anyString(), any(), any())).thenReturn(List.of(
                weeklyIndex(LocalDate.of(2026, 1, 9), "100"),
                weeklyIndex(LocalDate.of(2026, 1, 12), "105"),
                weeklyIndex(LocalDate.of(2026, 1, 13), "110")));

        BenchmarkComparison result = statsService.getHousingBenchmarkComparison(
                USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD, "1100000000",
                LocalDate.of(2026, 1, 9), LocalDate.of(2026, 1, 13));

        assertThat(result.points()).extracting(BenchmarkPoint::baseDate)
                .containsExactly(LocalDate.of(2026, 1, 9), LocalDate.of(2026, 1, 12), LocalDate.of(2026, 1, 13));
        // 01-12는 아직 01-13 스냅샷(110)이 오지 않았으므로 직전 01-09 값(100)을 그대로 이어받는다
        assertThat(result.points().get(1).investmentIndex()).isEqualByComparingTo("100.0");
        // 01-13에서야 비로소 값이 갱신된다
        assertThat(result.points().getLast().investmentIndex()).isEqualByComparingTo("110.0");
    }

    @Test
    void 투자_종료_이후_조사일은_지수_고정_없이_스킵된다() {
        // 투자가 01-13에 종료되고 이후 재등록이 없다 — 01-20/01-27 조사일은
        // investmentByDate의 마지막 키(01-13)보다 뒤라 floorEntry가 01-13 값을
        // 그대로 반환해버리면 투자지수가 고정된 채 벤치마크만 계속 움직이는
        // 착시가 생긴다. 가드가 없으면 이 두 조사일도 결과에 포함된다.
        stubPortfolioWeekly(List.of(
                point("2026-01-09", "100.00"),
                point("2026-01-13", "110.00")), LocalDate.of(2026, 1, 9), LocalDate.of(2026, 1, 27));
        when(housingPriceIndexPort.findByMetricCodeAndRegionCodeAndBaseDateBetween(
                anyString(), anyString(), any(), any())).thenReturn(List.of(
                weeklyIndex(LocalDate.of(2026, 1, 9), "100"),
                weeklyIndex(LocalDate.of(2026, 1, 13), "110"),
                weeklyIndex(LocalDate.of(2026, 1, 20), "130"),
                weeklyIndex(LocalDate.of(2026, 1, 27), "150")));

        BenchmarkComparison result = statsService.getHousingBenchmarkComparison(
                USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD, "1100000000",
                LocalDate.of(2026, 1, 9), LocalDate.of(2026, 1, 27));

        // 투자 종료(01-13) 이후 조사일(01-20, 01-27)은 지수 고정 없이 스킵된다
        assertThat(result.points()).extracting(BenchmarkPoint::baseDate)
                .containsExactly(LocalDate.of(2026, 1, 9), LocalDate.of(2026, 1, 13));
        assertThat(result.period().toDate()).isEqualTo(LocalDate.of(2026, 1, 13));
    }

    @Test
    void 아파트_벤치마크는_지정된_regionCode의_지수를_조회하고_지역명을_동적으로_채운다() {
        stubPortfolioWeekly(List.of(
                point("2026-01-05", "100.00"),
                point("2026-02-23", "184.20")), LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 23));
        when(housingPriceIndexPort.findByMetricCodeAndRegionCodeAndBaseDateBetween(
                eq(HousingPriceIndex.METRIC_WEEKLY_APT_SALE_PRICE_INDEX), eq("2600000000"), any(), any()))
                .thenReturn(List.of(
                        new HousingPriceIndex(HousingPriceIndex.SOURCE_KBLAND,
                                HousingPriceIndex.METRIC_WEEKLY_APT_SALE_PRICE_INDEX,
                                "2600000000", "부산", LocalDate.of(2026, 1, 5), new BigDecimal("100"),
                                null, java.time.Instant.parse("2026-02-16T00:00:00Z")),
                        new HousingPriceIndex(HousingPriceIndex.SOURCE_KBLAND,
                                HousingPriceIndex.METRIC_WEEKLY_APT_SALE_PRICE_INDEX,
                                "2600000000", "부산", LocalDate.of(2026, 2, 23), new BigDecimal("110"),
                                null, java.time.Instant.parse("2026-02-16T00:00:00Z"))));

        BenchmarkComparison result = statsService.getHousingBenchmarkComparison(
                USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD, "2600000000",
                LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 23));

        assertThat(result.benchmark().regionCode()).isEqualTo("2600000000");
        assertThat(result.benchmark().regionName()).isEqualTo("부산");
        assertThat(result.benchmark().label()).isEqualTo("부산 아파트 매매가격지수");
        verify(housingPriceIndexPort).findByMetricCodeAndRegionCodeAndBaseDateBetween(
                HousingPriceIndex.METRIC_WEEKLY_APT_SALE_PRICE_INDEX, "2600000000",
                LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 23));
    }

    @Test
    void 투자_시작_전_KB_조사일은_스킵하고_이후_조사일부터_비교한다() {
        stubPortfolioWeekly(List.of(
                point("2026-02-02", "100.00"),
                point("2026-02-23", "110.00")), LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 23));
        // 1/5 조사일은 투자 시작(2/2) 이전이라 as-of 값이 없어 스킵된다
        when(housingPriceIndexPort.findByMetricCodeAndRegionCodeAndBaseDateBetween(
                anyString(), anyString(), any(), any())).thenReturn(List.of(
                weeklyIndex(LocalDate.of(2026, 1, 5), "90"),
                weeklyIndex(LocalDate.of(2026, 2, 2), "100"),
                weeklyIndex(LocalDate.of(2026, 2, 23), "121")));

        BenchmarkComparison result = statsService.getHousingBenchmarkComparison(
                USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD, "1100000000",
                LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 23));

        assertThat(result.points()).extracting(BenchmarkPoint::baseDate)
                .containsExactly(LocalDate.of(2026, 2, 2), LocalDate.of(2026, 2, 23));
    }

    @Test
    void 주간_지수의_고점_대비_최대낙폭을_계산한다() {
        stubPortfolioWeekly(List.of(
                point("2026-01-05", "100.00"),
                point("2026-01-19", "80.00"),
                point("2026-02-02", "120.00")), LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 2));
        when(housingPriceIndexPort.findByMetricCodeAndRegionCodeAndBaseDateBetween(
                anyString(), anyString(), any(), any())).thenReturn(List.of(
                weeklyIndex(LocalDate.of(2026, 1, 5), "100"),
                weeklyIndex(LocalDate.of(2026, 1, 19), "90"),
                weeklyIndex(LocalDate.of(2026, 2, 2), "135")));

        BenchmarkComparison result = statsService.getHousingBenchmarkComparison(
                USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD, "1100000000",
                LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 2));

        assertThat(result.summary().investmentMaxDrawdown()).isEqualByComparingTo("-0.2");
        assertThat(result.summary().benchmarkMaxDrawdown()).isEqualByComparingTo("-0.1");
    }

    @Test
    void 소유한_개별_전략만_조회하고_전략_메타데이터를_반환한다() {
        stubStrategyWeekly(List.of(
                point("2026-01-05", "100.00"),
                point("2026-02-23", "110.00")), LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 23));
        when(housingPriceIndexPort.findByMetricCodeAndRegionCodeAndBaseDateBetween(
                anyString(), anyString(), any(), any())).thenReturn(weeklyIndices());

        BenchmarkComparison result = statsService.getHousingBenchmarkComparison(
                USER_ID, BenchmarkScope.STRATEGY, STRATEGY_ID, Currency.USD, "1100000000",
                LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 23));

        assertThat(result.strategy().id()).isEqualTo(STRATEGY_ID);
        assertThat(result.strategy().type()).isEqualTo(StrategyType.INFINITE);
        assertThat(result.strategy().ticker()).isEqualTo(StrategyTicker.SOXL);
        verify(investmentPointsQueryService).fetch(eq(USER_ID), eq(InvestmentPointsScope.STRATEGY), eq(STRATEGY_ID),
                any(), any(), any());
    }

    // 소유권 검증은 investmentPointsQueryService.fetch() 내부(trading-core 직접 호출)에서 일어난다 —
    // 본체를 먼저 구하므로 인가 실패 시 환율 조회는 일어나지 않는다
    @Test
    void 소유하지_않은_전략은_예외를_전파하고_환율을_조회하지_않는다() {
        when(investmentPointsQueryService.fetch(eq(USER_ID), eq(InvestmentPointsScope.STRATEGY), eq(STRATEGY_ID),
                any(), any(), any()))
                .thenThrow(new SecurityException("소유하지 않은 계좌입니다"));

        assertThatThrownBy(() -> statsService.getHousingBenchmarkComparison(
                USER_ID, BenchmarkScope.STRATEGY, STRATEGY_ID, Currency.USD, "1100000000", FROM, TO))
                .isInstanceOf(SecurityException.class);

        verify(exchangeRateClient, never()).usdKrw();
    }

    @Test
    void 역전된_기간은_데이터를_읽기_전에_거부한다() {
        assertThatThrownBy(() -> statsService.getHousingBenchmarkComparison(
                USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD, "1100000000", TO, FROM))
                .isInstanceOf(IllegalArgumentException.class);

        verifyNoInteractions(investmentPointsQueryService, housingPriceIndexPort, exchangeRateClient);
    }

    @Test
    void 투자_데이터가_없으면_NO_INVESTMENT_DATA를_반환한다() {
        stubPortfolioWeekly(List.of(), FROM, TO);
        when(housingPriceIndexPort.findByMetricCodeAndRegionCodeAndBaseDateBetween(
                anyString(), anyString(), any(), any())).thenReturn(weeklyIndices());

        BenchmarkComparison result = statsService.getHousingBenchmarkComparison(
                USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD, "1100000000", FROM, TO);

        assertThat(result.points()).isEmpty();
        assertThat(result.summary()).isNull();
        assertThat(result.emptyReason()).isEqualTo("NO_INVESTMENT_DATA");
        verify(exchangeRateClient).usdKrw();
    }

    @Test
    void 공통_조사일이_두_개_미만이면_INSUFFICIENT_COMMON_MONTHS를_반환한다() {
        stubWeeklyPortfolioComparison("100.00", "110.00");
        when(housingPriceIndexPort.findByMetricCodeAndRegionCodeAndBaseDateBetween(
                anyString(), anyString(), any(), any()))
                .thenReturn(List.of(weeklyIndex(LocalDate.of(2026, 1, 5), "100")));

        BenchmarkComparison result = statsService.getHousingBenchmarkComparison(
                USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD, "1100000000",
                LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 23));

        assertThat(result.points()).isEmpty();
        assertThat(result.summary()).isNull();
        assertThat(result.emptyReason()).isEqualTo("INSUFFICIENT_COMMON_MONTHS");
    }

    @Test
    void 시계열_조회는_from_to를_그대로_port에_전달한다() {
        when(housingBenchmarkPricePort.findByMetricCodeAndRegionCodeAndBaseMonthBetween(
                HousingBenchmarkPrice.METRIC_APT_QTE_SALE_PRICE, "1100000000", FROM, TO))
                .thenReturn(benchmarkPrices());

        List<HousingBenchmarkPrice> result = statsService.getHousingBenchmarkSeries(FROM, TO, null);

        assertThat(result).isEqualTo(benchmarkPrices());
        verify(housingBenchmarkPricePort).findByMetricCodeAndRegionCodeAndBaseMonthBetween(
                HousingBenchmarkPrice.METRIC_APT_QTE_SALE_PRICE, "1100000000", FROM, TO);
    }

    @Test
    void 시계열_조회는_from_to가_모두_없으면_최소날짜부터_오늘까지_조회한다() {
        when(housingBenchmarkPricePort.findByMetricCodeAndRegionCodeAndBaseMonthBetween(
                anyString(), anyString(), any(), any())).thenReturn(List.of());
        ArgumentCaptor<LocalDate> fromCaptor = ArgumentCaptor.forClass(LocalDate.class);
        ArgumentCaptor<LocalDate> toCaptor = ArgumentCaptor.forClass(LocalDate.class);

        statsService.getHousingBenchmarkSeries(null, null, null);

        verify(housingBenchmarkPricePort).findByMetricCodeAndRegionCodeAndBaseMonthBetween(
                eq(HousingBenchmarkPrice.METRIC_APT_QTE_SALE_PRICE), eq("1100000000"),
                fromCaptor.capture(), toCaptor.capture());
        assertThat(fromCaptor.getValue()).isEqualTo(LocalDate.of(2000, 1, 1));
        assertThat(toCaptor.getValue()).isEqualTo(LocalDate.now(FixedClockTestConfig.FIXED));
    }

    @Test
    void 시계열_조회는_역전된_기간을_거부한다() {
        assertThatThrownBy(() -> statsService.getHousingBenchmarkSeries(TO, FROM, null))
                .isInstanceOf(IllegalArgumentException.class);

        verifyNoInteractions(housingBenchmarkPricePort);
    }

    @Test
    void 시계열_조회는_지정된_regionCode를_그대로_port에_전달한다() {
        when(housingBenchmarkPricePort.findByMetricCodeAndRegionCodeAndBaseMonthBetween(
                HousingBenchmarkPrice.METRIC_APT_QTE_SALE_PRICE, "2600000000", FROM, TO))
                .thenReturn(List.of());

        statsService.getHousingBenchmarkSeries(FROM, TO, "2600000000");

        verify(housingBenchmarkPricePort).findByMetricCodeAndRegionCodeAndBaseMonthBetween(
                HousingBenchmarkPrice.METRIC_APT_QTE_SALE_PRICE, "2600000000", FROM, TO);
    }

    @Test
    void 시계열_조회는_공백_regionCode를_서울로_대체한다() {
        when(housingBenchmarkPricePort.findByMetricCodeAndRegionCodeAndBaseMonthBetween(
                HousingBenchmarkPrice.METRIC_APT_QTE_SALE_PRICE, "1100000000", FROM, TO))
                .thenReturn(List.of());

        statsService.getHousingBenchmarkSeries(FROM, TO, "  ");

        verify(housingBenchmarkPricePort).findByMetricCodeAndRegionCodeAndBaseMonthBetween(
                HousingBenchmarkPrice.METRIC_APT_QTE_SALE_PRICE, "1100000000", FROM, TO);
    }

    @Test
    void 매매가격지수_시계열_조회는_from_to를_그대로_port에_전달한다() {
        when(housingPriceIndexPort.findByMetricCodeAndRegionCodeAndBaseDateBetween(
                HousingPriceIndex.METRIC_WEEKLY_APT_SALE_PRICE_INDEX, "1100000000", FROM, TO))
                .thenReturn(weeklyIndices());

        List<HousingPriceIndex> result = statsService.getHousingPriceIndexSeries(FROM, TO, null);

        assertThat(result).isEqualTo(weeklyIndices());
        verify(housingPriceIndexPort).findByMetricCodeAndRegionCodeAndBaseDateBetween(
                HousingPriceIndex.METRIC_WEEKLY_APT_SALE_PRICE_INDEX, "1100000000", FROM, TO);
    }

    @Test
    void 매매가격지수_시계열_조회는_from_to가_모두_없으면_최소날짜부터_오늘까지_조회한다() {
        when(housingPriceIndexPort.findByMetricCodeAndRegionCodeAndBaseDateBetween(
                anyString(), anyString(), any(), any())).thenReturn(List.of());
        ArgumentCaptor<LocalDate> fromCaptor = ArgumentCaptor.forClass(LocalDate.class);
        ArgumentCaptor<LocalDate> toCaptor = ArgumentCaptor.forClass(LocalDate.class);

        statsService.getHousingPriceIndexSeries(null, null, null);

        verify(housingPriceIndexPort).findByMetricCodeAndRegionCodeAndBaseDateBetween(
                eq(HousingPriceIndex.METRIC_WEEKLY_APT_SALE_PRICE_INDEX), eq("1100000000"),
                fromCaptor.capture(), toCaptor.capture());
        assertThat(fromCaptor.getValue()).isEqualTo(LocalDate.of(2000, 1, 1));
        assertThat(toCaptor.getValue()).isEqualTo(LocalDate.now(FixedClockTestConfig.FIXED));
    }

    @Test
    void 매매가격지수_시계열_조회는_역전된_기간을_거부한다() {
        assertThatThrownBy(() -> statsService.getHousingPriceIndexSeries(TO, FROM, null))
                .isInstanceOf(IllegalArgumentException.class);

        verifyNoInteractions(housingPriceIndexPort);
    }

    @Test
    void 매매가격지수_시계열_조회는_지정된_regionCode를_그대로_port에_전달한다() {
        when(housingPriceIndexPort.findByMetricCodeAndRegionCodeAndBaseDateBetween(
                HousingPriceIndex.METRIC_WEEKLY_APT_SALE_PRICE_INDEX, "2600000000", FROM, TO))
                .thenReturn(List.of());

        statsService.getHousingPriceIndexSeries(FROM, TO, "2600000000");

        verify(housingPriceIndexPort).findByMetricCodeAndRegionCodeAndBaseDateBetween(
                HousingPriceIndex.METRIC_WEEKLY_APT_SALE_PRICE_INDEX, "2600000000", FROM, TO);
    }

    @Test
    void 매매가격지수_시계열_조회는_공백_regionCode를_서울로_대체한다() {
        when(housingPriceIndexPort.findByMetricCodeAndRegionCodeAndBaseDateBetween(
                HousingPriceIndex.METRIC_WEEKLY_APT_SALE_PRICE_INDEX, "1100000000", FROM, TO))
                .thenReturn(List.of());

        statsService.getHousingPriceIndexSeries(FROM, TO, "  ");

        verify(housingPriceIndexPort).findByMetricCodeAndRegionCodeAndBaseDateBetween(
                HousingPriceIndex.METRIC_WEEKLY_APT_SALE_PRICE_INDEX, "1100000000", FROM, TO);
    }

    @Test
    void 지역_카탈로그는_주간_지수_port_결과를_그대로_반환한다() {
        List<HousingBenchmarkRegion> regions = List.of(
                new HousingBenchmarkRegion("1100000000", "서울"),
                new HousingBenchmarkRegion("2600000000", "부산"));
        when(housingPriceIndexPort.findDistinctRegions(HousingPriceIndex.METRIC_WEEKLY_APT_SALE_PRICE_INDEX))
                .thenReturn(regions);

        List<HousingBenchmarkRegion> result = statsService.getHousingBenchmarkRegions();

        assertThat(result).isEqualTo(regions);
    }

    @Test
    void ETF_가격_시계열_조회는_symbol_from_to를_그대로_port에_전달한다() {
        when(indexPricePort.findBySymbolAndRange("SPY", FROM, TO)).thenReturn(spyPrices());

        List<IndexPrice> result = statsService.getEtfPriceSeries(FROM, TO, EtfBenchmarkSymbol.SPY);

        assertThat(result).isEqualTo(spyPrices());
        verify(indexPricePort).findBySymbolAndRange("SPY", FROM, TO);
    }

    @Test
    void ETF_가격_시계열_조회는_from_to가_모두_없으면_최소날짜부터_오늘까지_조회한다() {
        when(indexPricePort.findBySymbolAndRange(anyString(), any(), any())).thenReturn(List.of());
        ArgumentCaptor<LocalDate> fromCaptor = ArgumentCaptor.forClass(LocalDate.class);
        ArgumentCaptor<LocalDate> toCaptor = ArgumentCaptor.forClass(LocalDate.class);

        statsService.getEtfPriceSeries(null, null, EtfBenchmarkSymbol.QQQ);

        verify(indexPricePort).findBySymbolAndRange(eq("QQQ"), fromCaptor.capture(), toCaptor.capture());
        assertThat(fromCaptor.getValue()).isEqualTo(LocalDate.of(2000, 1, 1));
        assertThat(toCaptor.getValue()).isEqualTo(LocalDate.now(FixedClockTestConfig.FIXED));
    }

    @Test
    void ETF_가격_시계열_조회는_역전된_기간을_거부한다() {
        assertThatThrownBy(() -> statsService.getEtfPriceSeries(TO, FROM, EtfBenchmarkSymbol.SPY))
                .isInstanceOf(IllegalArgumentException.class);

        verifyNoInteractions(indexPricePort);
    }

    // ── ETF 벤치마크 비교 ────────────────────────────────────────────────────

    private static List<IndexPrice> spyPrices() {
        return List.of(
                new IndexPrice("SPY", LocalDate.of(2026, 1, 30), new BigDecimal("400.00")),
                new IndexPrice("SPY", LocalDate.of(2026, 2, 27), new BigDecimal("440.00")));
    }

    @Test
    void ETF_벤치마크_비교는_다운샘플링_없이_거래일별_교집합으로_비교한다() {
        // IndexPrice.tradeDate는 US 거래일 원본이라 BenchmarkService가 KST로 +1일 보정한다.
        // 투자 시리즈는 그 보정된 KST 날짜(1/6, 1/7, 2/28)에 맞춰 배치한다.
        when(investmentPointsQueryService.fetch(eq(USER_ID), eq(InvestmentPointsScope.PORTFOLIO), isNull(),
                any(), any(), any()))
                .thenReturn(result(List.of(
                        point("2026-01-06", "100.00"),
                        point("2026-01-07", "102.00"),
                        point("2026-02-28", "184.20")), FROM, TO, null, Currency.USD));
        List<IndexPrice> prices = List.of(
                new IndexPrice("SPY", LocalDate.of(2026, 1, 5), new BigDecimal("400.00")),
                new IndexPrice("SPY", LocalDate.of(2026, 1, 6), new BigDecimal("404.00")),
                new IndexPrice("SPY", LocalDate.of(2026, 2, 27), new BigDecimal("440.00")));
        when(indexPricePort.findBySymbolAndRange(eq("SPY"), any(), any())).thenReturn(prices);
        when(exchangeRateClient.usdKrw()).thenReturn(rate("1365.20"));

        BenchmarkComparison result = statsService.getEtfBenchmarkComparison(
                USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD, EtfBenchmarkSymbol.SPY, FROM, TO);

        assertThat(result.benchmark().assetType()).isEqualTo(BenchmarkAssetType.ETF);
        assertThat(result.benchmark().symbol()).isEqualTo("SPY");
        assertThat(result.benchmark().regionCode()).isNull();
        assertThat(result.benchmark().regionName()).isNull();
        assertThat(result.benchmark().label()).isEqualTo("SPY (SPDR S&P 500 ETF Trust)");
        // US 거래일 원본 2/27 + 1일 보정 = KST 2/28
        assertThat(result.benchmark().sourceUpdatedDate()).isEqualTo(LocalDate.of(2026, 2, 28));
        // 다운샘플링 없이 IndexPrice가 존재하는 3개 거래일이 +1일 보정된 KST 날짜로 그대로 포인트가 생긴다.
        assertThat(result.points()).extracting(BenchmarkPoint::baseDate)
                .containsExactly(LocalDate.of(2026, 1, 6), LocalDate.of(2026, 1, 7), LocalDate.of(2026, 2, 28));
        assertThat(result.points().getFirst().investmentIndex()).isEqualByComparingTo("100.0");
        assertThat(result.points().getFirst().benchmarkIndex()).isEqualByComparingTo("100.0");
        assertThat(result.points().get(1).investmentIndex()).isEqualByComparingTo("102.0");
        assertThat(result.points().get(1).benchmarkIndex()).isEqualByComparingTo(
                new BigDecimal("404.00").divide(new BigDecimal("400.00"), 10, java.math.RoundingMode.HALF_UP)
                        .multiply(new BigDecimal("100")));
        // 캘린더 인접 여부와 무관하게(1/7 -> 2/28) 항상 직전 공통일 대비 수익률을 계산한다.
        assertThat(result.points().get(1).investmentPeriodReturn()).isEqualByComparingTo("0.02");
        assertThat(result.points().getLast().investmentIndex()).isEqualByComparingTo("184.2");
        assertThat(result.points().getLast().benchmarkIndex()).isEqualByComparingTo(
                new BigDecimal("440.00").divide(new BigDecimal("400.00"), 10, java.math.RoundingMode.HALF_UP)
                        .multiply(new BigDecimal("100")));
        assertThat(result.emptyReason()).isNull();
        assertThat(result.currentExchangeRate().midRate()).isEqualByComparingTo("1365.20");

        // US 거래일 +1일 보정 때문에 조회 하한은 effectiveFrom 하루 전
        verify(indexPricePort).findBySymbolAndRange(
                "SPY", LocalDate.of(2025, 12, 31), LocalDate.of(2026, 2, 28));
    }

    @Test
    void ETF_비교는_to가_없으면_오늘까지_조회한다() {
        LocalDate today = LocalDate.now(FixedClockTestConfig.FIXED);
        when(investmentPointsQueryService.fetch(eq(USER_ID), eq(InvestmentPointsScope.PORTFOLIO), isNull(),
                any(), any(), any()))
                .thenReturn(result(
                        List.of(point(today.toString(), "100.00")), today, today, null, Currency.USD));
        when(indexPricePort.findBySymbolAndRange(eq("SPY"), any(), any())).thenReturn(List.of());
        when(exchangeRateClient.usdKrw()).thenReturn(rate("1365.20"));

        statsService.getEtfBenchmarkComparison(
                USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD, EtfBenchmarkSymbol.SPY, null, null);

        // 매일 갱신되는 데이터라 월 단위 clamp 없이 [effectiveFrom-1일, effectiveTo]를 그대로 조회한다
        verify(indexPricePort).findBySymbolAndRange("SPY", today.minusDays(1), today);
    }

    @Test
    void ETF_가격_데이터가_없으면_INSUFFICIENT_COMMON_MONTHS를_반환한다() {
        when(investmentPointsQueryService.fetch(eq(USER_ID), eq(InvestmentPointsScope.PORTFOLIO), isNull(),
                any(), any(), any()))
                .thenReturn(result(List.of(
                        point("2026-01-31", "100.00"),
                        point("2026-02-28", "184.20")), FROM, TO, null, Currency.USD));
        when(indexPricePort.findBySymbolAndRange(eq("SPY"), any(), any())).thenReturn(List.of());

        BenchmarkComparison result = statsService.getEtfBenchmarkComparison(
                USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD, EtfBenchmarkSymbol.SPY, FROM, TO);

        assertThat(result.points()).isEmpty();
        assertThat(result.summary()).isNull();
        assertThat(result.emptyReason()).isEqualTo("INSUFFICIENT_COMMON_MONTHS");
    }

    @Test
    void ETF_비교도_소유한_개별_전략만_조회하고_전략_메타데이터를_반환한다() {
        when(investmentPointsQueryService.fetch(eq(USER_ID), eq(InvestmentPointsScope.STRATEGY), eq(STRATEGY_ID),
                any(), any(), any()))
                .thenReturn(result(List.of(
                        point("2026-01-31", "100.00"),
                        point("2026-02-28", "110.00")), FROM, TO, STRATEGY, Currency.USD));
        when(indexPricePort.findBySymbolAndRange(eq("QQQ"), any(), any())).thenReturn(spyPrices());

        BenchmarkComparison result = statsService.getEtfBenchmarkComparison(
                USER_ID, BenchmarkScope.STRATEGY, STRATEGY_ID, Currency.USD, EtfBenchmarkSymbol.QQQ, FROM, TO);

        assertThat(result.strategy().id()).isEqualTo(STRATEGY_ID);
        verify(investmentPointsQueryService).fetch(eq(USER_ID), eq(InvestmentPointsScope.STRATEGY), eq(STRATEGY_ID),
                any(), any(), any());
    }

    @Test
    void ETF_비교도_소유하지_않은_전략은_예외를_그대로_전파한다() {
        when(investmentPointsQueryService.fetch(eq(USER_ID), eq(InvestmentPointsScope.STRATEGY), eq(STRATEGY_ID),
                any(), any(), any()))
                .thenThrow(new SecurityException("소유하지 않은 계좌입니다"));

        assertThatThrownBy(() -> statsService.getEtfBenchmarkComparison(
                USER_ID, BenchmarkScope.STRATEGY, STRATEGY_ID, Currency.USD, EtfBenchmarkSymbol.SPY, FROM, TO))
                .isInstanceOf(SecurityException.class);

        verifyNoInteractions(indexPricePort);
    }

    @Test
    void ETF_비교도_전략_scope에는_strategyId가_필요하다() {
        assertThatThrownBy(() -> statsService.getEtfBenchmarkComparison(
                USER_ID, BenchmarkScope.STRATEGY, null, Currency.USD, EtfBenchmarkSymbol.SPY, FROM, TO))
                .isInstanceOf(IllegalArgumentException.class);

        verifyNoInteractions(investmentPointsQueryService, housingBenchmarkPricePort, exchangeRateClient, indexPricePort);
    }

    @Test
    void 환율_조회_실패는_null로_격리한다() {
        stubWeeklyPortfolioComparison("100.00", "184.20");
        when(exchangeRateClient.usdKrw()).thenThrow(new IllegalStateException("환율 장애"));

        for (int invocation = 0; invocation < 2; invocation++) {
            BenchmarkComparison result = statsService.getHousingBenchmarkComparison(
                    USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD, "1100000000",
                    LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 23));
            assertThat(result.currentExchangeRate()).isNull();
            assertThat(result.points()).isNotEmpty();
        }

        verify(exchangeRateClient, times(2)).usdKrw();
    }

    // ── 벤치마크 비교 캐시(TTL 10분) + 환율 후결합 ───────────────────────────

    @Test
    void 벤치마크_비교는_같은_파라미터_재조회시_본체는_캐시하고_환율은_매번_재조회한다() {
        stubWeeklyPortfolioComparison("100.00", "184.20");
        when(exchangeRateClient.usdKrw()).thenReturn(rate("1365.20"));

        BenchmarkComparison first = statsService.getHousingBenchmarkComparison(
                USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD, "1100000000",
                LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 23));
        BenchmarkComparison second = statsService.getHousingBenchmarkComparison(
                USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD, "1100000000",
                LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 23));

        assertThat(second.points()).isEqualTo(first.points());
        // 본체(trading-core+DB) 조회는 캐시 hit이라 1회만 — investmentPointsQueryService/housingPriceIndexPort 둘 다 검증
        verify(investmentPointsQueryService, times(1)).fetch(any(), any(), any(), any(), any(), any());
        verify(housingPriceIndexPort, times(1)).findByMetricCodeAndRegionCodeAndBaseDateBetween(
                anyString(), anyString(), any(), any());
        // 환율은 비교 본체 캐시 대상이 아니라 응답마다 후결합(클라이언트가 자체 캐시)
        verify(exchangeRateClient, times(2)).usdKrw();
    }

    @Test
    void invalidateUserCache_후_재조회시_본체를_다시_계산한다() {
        stubWeeklyPortfolioComparison("100.00", "184.20");
        when(exchangeRateClient.usdKrw()).thenReturn(rate("1365.20"));

        statsService.getHousingBenchmarkComparison(USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD,
                "1100000000", LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 23));
        statsService.invalidateUserCache(UUID.randomUUID()); // 다른 사용자 무효화는 영향 없음
        statsService.getHousingBenchmarkComparison(USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD,
                "1100000000", LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 23));
        statsService.invalidateUserCache(USER_ID);
        statsService.getHousingBenchmarkComparison(USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD,
                "1100000000", LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 23));

        verify(investmentPointsQueryService, times(2)).fetch(any(), any(), any(), any(), any(), any());
    }

    @Test
    void PORTFOLIO_벤치마크_캐시는_통화별로_분리된다() {
        LocalDate from = LocalDate.of(2026, 1, 5);
        LocalDate to = LocalDate.of(2026, 2, 23);
        when(investmentPointsQueryService.fetch(eq(USER_ID), eq(InvestmentPointsScope.PORTFOLIO), isNull(), any(), any(), any()))
                .thenAnswer(inv -> result(
                        List.of(point("2026-01-05", "100.00"), point("2026-02-23", "110.00")), from, to, null, inv.getArgument(3)));
        when(exchangeRateClient.usdKrw()).thenReturn(rate("1365.20"));

        BenchmarkComparison usd = statsService.getHousingBenchmarkComparison(
                USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD, "1100000000", from, to);
        BenchmarkComparison krw = statsService.getHousingBenchmarkComparison(
                USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.KRW, "1100000000", from, to);

        assertThat(usd.investmentCurrency()).isEqualTo(Currency.USD);
        assertThat(krw.investmentCurrency()).isEqualTo(Currency.KRW);
        verify(investmentPointsQueryService, times(1)).fetch(any(), any(), any(), eq(Currency.USD), any(), any());
        verify(investmentPointsQueryService, times(1)).fetch(any(), any(), any(), eq(Currency.KRW), any(), any());
    }

    @Test
    void 벤치마크_비교는_regionCode가_다르면_별도_캐시_키로_본체를_재계산한다() {
        stubWeeklyPortfolioComparison("100.00", "184.20");
        when(exchangeRateClient.usdKrw()).thenReturn(rate("1365.20"));

        statsService.getHousingBenchmarkComparison(USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD,
                "1100000000", LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 23));
        statsService.getHousingBenchmarkComparison(USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD,
                "2600000000", LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 23));

        // regionCode가 캐시 키에 포함되므로 본체(trading-core+DB)가 각각 다시 조회된다
        verify(investmentPointsQueryService, times(2)).fetch(any(), any(), any(), any(), any(), any());
        verify(housingPriceIndexPort, times(2)).findByMetricCodeAndRegionCodeAndBaseDateBetween(
                anyString(), anyString(), any(), any());
    }

    @Test
    void 벤치마크_본체_계산_실패는_원본_예외를_그대로_전파한다() {
        stubPortfolioWeekly(List.of(
                point("2026-01-05", "100.00"),
                point("2026-02-23", "184.20")), LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 23));
        RuntimeException boom = new IllegalStateException("벤치마크 조회 실패");
        when(housingPriceIndexPort.findByMetricCodeAndRegionCodeAndBaseDateBetween(
                anyString(), anyString(), any(), any())).thenThrow(boom);

        assertThatThrownBy(() -> statsService.getHousingBenchmarkComparison(
                USER_ID, BenchmarkScope.PORTFOLIO, null, Currency.USD, "1100000000",
                LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 23)))
                .isSameAs(boom);
    }
}
