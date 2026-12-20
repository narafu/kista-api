package com.kista.api.benchmark.adapter.in.web.dto;

import org.jspecify.annotations.Nullable;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.kista.api.benchmark.domain.model.BenchmarkComparison;
import com.kista.api.benchmark.domain.model.BenchmarkEmptyReason;
import com.kista.api.benchmark.domain.model.BenchmarkPoint;
import com.kista.api.benchmark.domain.model.PerformanceComparisonSummary;
import com.kista.api.benchmark.domain.model.StrategyRef;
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
                        comparison.notice()),
                comparison.emptyReason());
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
