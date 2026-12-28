package com.kista.api.benchmark.domain.model;

import java.math.BigDecimal;
import java.time.LocalDate;

// 투자 누적지수 시점 — 벤치마크 계산 입력(narrowing: trading-core InvestmentPoint의 날짜·지수만). InvestmentSeries.from()이 옮긴다
// 구간 수익률은 BenchmarkComparisonBuilder가 지수로 다시 계산하므로 싣지 않는다
public record InvestmentPoint(
        LocalDate baseDate,
        BigDecimal investmentIndex
) {
}
