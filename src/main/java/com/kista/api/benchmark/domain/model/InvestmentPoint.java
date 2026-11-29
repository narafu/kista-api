package com.kista.api.benchmark.domain.model;

import java.math.BigDecimal;
import java.time.LocalDate;

// 투자 누적지수 시점 — 벤치마크 계산 입력. trading-core InvestmentPointsResult는 InvestmentSeries.from()이 이 타입으로 옮긴다
public record InvestmentPoint(
        LocalDate baseDate,
        BigDecimal investmentIndex,
        BigDecimal periodReturn
) {
}
