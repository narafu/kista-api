package com.kista.api.benchmark.domain.model;

import java.time.LocalDate;
import java.util.List;
import java.util.Objects;

// 아파트 주간 매매가격지수 원본 시계열과 조회 기간 상승률(첫·마지막 유효 지수 기준) — 투자 성과와 무관
public record HousingPriceIndexSeries(List<HousingPriceIndex> indices, LocalDate sourceUpdatedDate, GrowthRate growth) {

    public static HousingPriceIndexSeries of(List<HousingPriceIndex> indices) {
        LocalDate sourceUpdatedDate = indices.stream()
                .map(HousingPriceIndex::sourceUpdatedDate)
                .filter(Objects::nonNull)
                .max(LocalDate::compareTo)
                .orElse(null);
        return new HousingPriceIndexSeries(indices, sourceUpdatedDate,
                GrowthRate.byDays(indices, HousingPriceIndex::baseDate, HousingPriceIndex::indexValue));
    }
}
