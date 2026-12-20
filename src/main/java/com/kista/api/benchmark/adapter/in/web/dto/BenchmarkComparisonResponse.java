package com.kista.api.benchmark.adapter.in.web.dto;

import org.jspecify.annotations.Nullable;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.kista.api.benchmark.domain.model.BenchmarkAssetType;
import com.kista.api.benchmark.domain.model.BenchmarkComparison;
import com.kista.api.benchmark.domain.model.BenchmarkEmptyReason;
import com.kista.api.benchmark.domain.model.BenchmarkPoint;
import com.kista.api.benchmark.domain.model.PerformanceComparisonSummary;
import com.kista.api.benchmark.domain.model.StrategyRef;
import com.kista.shared.kernel.Currency;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

// 주택·ETF 비교 공용 응답 — openapi 스키마명은 kista-ui 생성 타입 계약이라 HousingBenchmark* 접두사를 유지한다
@Schema(name = "HousingBenchmarkComparisonResponse")
public record BenchmarkComparisonResponse(
        String scope,
        @JsonInclude(JsonInclude.Include.ALWAYS)
        @Nullable StrategyInfo strategy,
        Benchmark benchmark,
        Period period,
        @JsonInclude(JsonInclude.Include.ALWAYS)
        @Nullable Summary summary,
        List<Point> points,
        @JsonInclude(JsonInclude.Include.ALWAYS)
        @Nullable CurrentExchangeRate currentExchangeRate,
        Quality quality,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Nullable BenchmarkEmptyReason emptyReason
) {
    private static final String NOTICE_PREFIX = "전략 운용 기록 기반 근사치입니다. ";
    private static final String HOUSING_SURVEY_NOTICE = "벤치마크 시점은 KB Land 주간 조사일(매주 월요일) 기준입니다.";

    @Schema(name = "HousingBenchmarkStrategyInfo")
    public record StrategyInfo(UUID id, String type, String ticker) {}

    @Schema(name = "HousingBenchmarkDefinition")
    public record Benchmark(
            String assetType,
            @Nullable String regionCode,
            @Nullable String regionName,
            @Nullable String symbol,
            String label,
            @Schema(format = "date") @Nullable LocalDate sourceUpdatedDate
    ) {}

    @Schema(name = "HousingBenchmarkPeriod")
    public record Period(
            @Schema(format = "date") @Nullable LocalDate fromDate,
            @Schema(format = "date") @Nullable LocalDate toDate,
            int pointCount
    ) {}

    @Schema(name = "HousingBenchmarkSummary")
    public record Summary(
            BigDecimal investmentCumulativeReturn,
            BigDecimal benchmarkCumulativeReturn,
            BigDecimal excessReturn,
            // 비교 구간이 1년(365일) 미만이면 연환산하지 않아 null이 내려간다
            @Nullable BigDecimal investmentAnnualizedReturn,
            @Nullable BigDecimal benchmarkAnnualizedReturn,
            BigDecimal investmentMaxDrawdown,
            BigDecimal benchmarkMaxDrawdown
    ) {}

    @Schema(name = "HousingBenchmarkPoint")
    public record Point(
            LocalDate baseDate,
            BigDecimal investmentIndex,
            BigDecimal benchmarkIndex,
            @Nullable BigDecimal investmentPeriodReturn,
            @Nullable BigDecimal benchmarkPeriodReturn
    ) {}

    @Schema(name = "HousingBenchmarkCurrentExchangeRate")
    public record CurrentExchangeRate(
            BigDecimal midRate,
            Instant fetchedAt,
            LocalDate rateDate,
            @Schema(allowableValues = "FRANKFURTER") String source
    ) {}

    @Schema(name = "HousingBenchmarkQuality")
    public record Quality(
            String method, String investmentCurrency, String benchmarkCurrency, String notice
    ) {}

    public static BenchmarkComparisonResponse from(BenchmarkComparison comparison) {
        StrategyRef strategy = comparison.strategy();
        BenchmarkComparison.Benchmark benchmark = comparison.benchmark();
        BenchmarkComparison.Period period = comparison.period();
        var rate = comparison.currentExchangeRate();
        boolean isEtf = benchmark.assetType() == BenchmarkAssetType.ETF;
        Currency investmentCurrency = comparison.investmentCurrency(); // STRATEGY=전략 계좌 통화, PORTFOLIO=요청 통화
        return new BenchmarkComparisonResponse(
                comparison.scope().name(),
                strategy == null ? null : new StrategyInfo(
                        strategy.id(), strategy.type().name(), strategy.ticker().name()),
                new Benchmark(
                        benchmark.assetType().name(), benchmark.regionCode(), benchmark.regionName(),
                        benchmark.symbol(), benchmark.label(), benchmark.sourceUpdatedDate()),
                new Period(period.fromDate(), period.toDate(), period.pointCount()),
                toSummary(comparison.summary()),
                comparison.points().stream().map(BenchmarkComparisonResponse::toPoint).toList(),
                rate == null ? null : new CurrentExchangeRate(
                        rate.midRate(), rate.fetchedAt(), rate.rateDate(), rate.source()),
                isEtf
                        ? new Quality("ESTIMATED_TIME_WEIGHTED_RETURN", investmentCurrency.name(), "USD",
                                notice(investmentCurrency, Currency.USD, ""))
                        : new Quality("ESTIMATED_TIME_WEIGHTED_RETURN", investmentCurrency.name(), "KRW",
                                notice(investmentCurrency, Currency.KRW, HOUSING_SURVEY_NOTICE)),
                comparison.emptyReason());
    }

    // 통화 안내 — 같은 통화면 "모두 X 기준", 다르면 각 통화를 밝히고 환율 미반영을 알린다
    private static String notice(Currency investment, Currency benchmark, String suffix) {
        String currencies = investment == benchmark
                ? (benchmark == Currency.USD
                        ? "투자와 ETF 벤치마크 모두 USD 기준이며 환율 변수가 없습니다. "
                        : "투자 성과와 아파트 매매가격지수 모두 KRW 기준입니다. ")
                : "투자 성과는 " + investment + ", "
                        + (benchmark == Currency.USD ? "ETF 벤치마크는 USD" : "아파트 매매가격지수는 KRW 현지 통화")
                        + " 기준이며 현재 환율은 성과 계산에 반영하지 않습니다. ";
        return (NOTICE_PREFIX + currencies + suffix).strip();
    }

    private static Summary toSummary(PerformanceComparisonSummary summary) {
        return summary == null ? null : new Summary(
                summary.investmentCumulativeReturn(), summary.benchmarkCumulativeReturn(),
                summary.excessReturn(), summary.investmentAnnualizedReturn(),
                summary.benchmarkAnnualizedReturn(), summary.investmentMaxDrawdown(),
                summary.benchmarkMaxDrawdown());
    }

    private static Point toPoint(BenchmarkPoint point) {
        return new Point(
                point.baseDate(), point.investmentIndex(), point.benchmarkIndex(),
                point.investmentPeriodReturn(), point.benchmarkPeriodReturn());
    }
}
