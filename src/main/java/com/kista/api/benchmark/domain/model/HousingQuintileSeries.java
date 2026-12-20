package com.kista.api.benchmark.domain.model;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

// 아파트 5분위 매매평균가격(월간) 원본 시계열과 분위별 조회 기간 상승률 — 분위마다 첫·끝 유효 시점이 달라 따로 계산한다
public record HousingQuintileSeries(
        List<HousingBenchmarkPrice> prices,
        LocalDate sourceUpdatedDate,
        List<GrowthRate> quintileGrowth // 1~5분위 순서
) {
    private static final List<Function<HousingBenchmarkPrice, BigDecimal>> QUINTILES = List.of(
            HousingBenchmarkPrice::firstQuintilePrice, HousingBenchmarkPrice::secondQuintilePrice,
            HousingBenchmarkPrice::thirdQuintilePrice, HousingBenchmarkPrice::fourthQuintilePrice,
            HousingBenchmarkPrice::fifthQuintilePrice);

    public static HousingQuintileSeries of(List<HousingBenchmarkPrice> prices) {
        LocalDate sourceUpdatedDate = prices.stream()
                .map(HousingBenchmarkPrice::sourceUpdatedDate)
                .filter(Objects::nonNull)
                .max(LocalDate::compareTo)
                .orElse(null);
        List<GrowthRate> growth = QUINTILES.stream()
                .map(price -> GrowthRate.byMonths(prices, HousingBenchmarkPrice::baseMonth, price))
                .toList();
        return new HousingQuintileSeries(prices, sourceUpdatedDate, growth);
    }
}
