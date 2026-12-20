package com.kista.api.benchmark.adapter.in.web.dto;

import org.jspecify.annotations.Nullable;
import com.kista.api.benchmark.domain.model.GrowthRate;
import com.kista.api.benchmark.domain.model.HousingQuintileSeries;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.function.Function;

// 아파트 5분위 매매평균가격 원본 시계열 (투자 성과와 무관) — 분위별 상승률은 HousingQuintileSeries가 계산한다
public record HousingBenchmarkSeriesResponse(List<Point> points, @Nullable LocalDate sourceUpdatedDate,
                                             QuintileRates quintileCagr,          // 분위별 연평균 상승률 — 12개월 미만이면 그 분위는 null
                                             QuintileRates quintilePeriodReturn) { // 분위별 조회 기간 상승률 — 유효 시점이 2개 미만이면 null

    // 분위별 비율(0.05=5%). 스키마명은 kista-ui 생성 타입 계약이라 유지한다
    @Schema(name = "HousingBenchmarkQuintileCagr")
    public record QuintileRates(
            @Nullable BigDecimal firstQuintile,
            @Nullable BigDecimal secondQuintile,
            @Nullable BigDecimal thirdQuintile,
            @Nullable BigDecimal fourthQuintile,
            @Nullable BigDecimal fifthQuintile) {

        // 1~5분위 순서의 상승률 목록에서 한 지표만 골라 담는다
        static QuintileRates of(List<GrowthRate> byQuintile, Function<GrowthRate, @Nullable BigDecimal> metric) {
            return new QuintileRates(metric.apply(byQuintile.get(0)), metric.apply(byQuintile.get(1)),
                    metric.apply(byQuintile.get(2)), metric.apply(byQuintile.get(3)), metric.apply(byQuintile.get(4)));
        }
    }

    @Schema(name = "HousingBenchmarkSeriesPoint")
    public record Point(
            LocalDate baseMonth,
            BigDecimal firstQuintilePrice,
            BigDecimal secondQuintilePrice,
            BigDecimal thirdQuintilePrice,
            BigDecimal fourthQuintilePrice,
            BigDecimal fifthQuintilePrice) {}

    public static HousingBenchmarkSeriesResponse from(HousingQuintileSeries series) {
        List<Point> points = series.prices().stream()
                .map(p -> new Point(p.baseMonth(), p.firstQuintilePrice(), p.secondQuintilePrice(),
                        p.thirdQuintilePrice(), p.fourthQuintilePrice(), p.fifthQuintilePrice()))
                .toList();
        List<GrowthRate> growth = series.quintileGrowth();
        return new HousingBenchmarkSeriesResponse(points, series.sourceUpdatedDate(),
                QuintileRates.of(growth, GrowthRate::cagr), QuintileRates.of(growth, GrowthRate::periodReturn));
    }
}
