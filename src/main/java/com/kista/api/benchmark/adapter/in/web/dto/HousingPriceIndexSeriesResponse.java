package com.kista.api.benchmark.adapter.in.web.dto;

import org.jspecify.annotations.Nullable;
import com.kista.api.benchmark.domain.model.HousingPriceIndexSeries;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

// 아파트 주간 매매가격지수 원본 시계열 (투자 성과와 무관)
public record HousingPriceIndexSeriesResponse(List<Point> points, @Nullable LocalDate sourceUpdatedDate,
                                              @Nullable BigDecimal cagr,           // 조회 기간 연평균 상승률(비율) — 1년 미만이면 null
                                              @Nullable BigDecimal periodReturn) { // 조회 기간 상승률(비율) — 유효 지수가 2개 미만이면 null

    @Schema(name = "HousingPriceIndexSeriesPoint")
    public record Point(LocalDate baseDate, BigDecimal indexValue) {}

    public static HousingPriceIndexSeriesResponse from(HousingPriceIndexSeries series) {
        List<Point> points = series.indices().stream()
                .map(i -> new Point(i.baseDate(), i.indexValue()))
                .toList();
        return new HousingPriceIndexSeriesResponse(points, series.sourceUpdatedDate(),
                series.growth().cagr(), series.growth().periodReturn());
    }
}
