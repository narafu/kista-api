package com.kista.api.benchmark.domain.model;

import java.util.List;

// ETF 원본 일별 종가 시계열과 조회 기간 상승률(첫·마지막 유효 종가 기준) — 투자 성과와 무관
public record EtfPriceSeries(List<IndexPrice> prices, GrowthRate growth) {

    public static EtfPriceSeries of(List<IndexPrice> prices) {
        return new EtfPriceSeries(prices, GrowthRate.byDays(prices, IndexPrice::tradeDate, IndexPrice::close));
    }
}
