package com.kista.api.admin.domain.model;

import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.trading.domain.model.StrategySummary;

import java.util.UUID;

// 사이클 ID 기준 전략 요약 — strategy_cycle.id → strategyId + strategy.type 배치 조회 결과
public record StrategySummaryResponse(
        UUID strategyId,            // 전략 ID
        StrategyType strategyType   // 전략 종류
) {
    // 도메인 StrategySummary → 응답용 요약
    public static StrategySummaryResponse from(StrategySummary s) {
        return new StrategySummaryResponse(s.strategyId(), s.strategyType());
    }
}
