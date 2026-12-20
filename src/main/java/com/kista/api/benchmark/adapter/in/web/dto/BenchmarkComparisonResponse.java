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
        @JsonInclude(JsonInclude.Include.ALWAYS)
        @Nullable Summary summary,
        List<Point> points,
        Quality quality,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Nullable BenchmarkEmptyReason emptyReason
) {
    private static final String NOTICE_PREFIX = "전략 운용 기록 기반 근사치입니다. ";
    private static final String HOUSING_NOTICE =
            "벤치마크 시점은 KB Land 주간 조사일(매주 월요일) 기준이며, 투자 최대 낙폭도 그 주간 시점으로 계산합니다.";
    private static final String ETF_NOTICE =
            "ETF는 배당을 넣지 않은 종가(분할만 조정) 기준이고, 날짜는 미국 거래일 다음 날(한국 날짜)입니다.";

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

    @Schema(name = "HousingBenchmarkQuality")
    public record Quality(
            String investmentCurrency, String benchmarkCurrency, String notice
    ) {}

    public static BenchmarkComparisonResponse from(BenchmarkComparison comparison) {
        StrategyRef strategy = comparison.strategy();
        BenchmarkComparison.Benchmark benchmark = comparison.benchmark();
        return new BenchmarkComparisonResponse(
                comparison.scope().name(),
                strategy == null ? null : new StrategyInfo(
                        strategy.id(), strategy.type().name(), strategy.ticker().name()),
                new Benchmark(
                        benchmark.assetType().name(), benchmark.regionCode(), benchmark.regionName(),
                        benchmark.symbol(), benchmark.label(), benchmark.sourceUpdatedDate()),
                toSummary(comparison.summary()),
                comparison.points().stream().map(BenchmarkComparisonResponse::toPoint).toList(),
                new Quality(comparison.investmentCurrency().name(), comparison.benchmarkCurrency().name(),
                        notice(comparison)),
                comparison.emptyReason());
    }

    // 비교 방식 안내 — 근사치임, 통화 기준(같으면 "모두 X", 다르면 각각 밝히고 환율 미반영), 자산별 시점·가격 기준
    private static String notice(BenchmarkComparison comparison) {
        boolean etf = comparison.benchmark().assetType() == BenchmarkAssetType.ETF;
        Currency investmentCurrency = comparison.investmentCurrency();
        String currencies = investmentCurrency == comparison.benchmarkCurrency()
                ? (etf
                        ? "투자와 ETF 벤치마크 모두 USD 기준이며 환율 변수가 없습니다. "
                        : "투자 성과와 아파트 매매가격지수 모두 KRW 기준입니다. ")
                : "투자 성과는 " + investmentCurrency + ", "
                        + (etf ? "ETF 벤치마크는 USD" : "아파트 매매가격지수는 KRW 현지 통화")
                        + " 기준이며 환율은 반영하지 않습니다. ";
        return NOTICE_PREFIX + currencies + (etf ? ETF_NOTICE : HOUSING_NOTICE);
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
