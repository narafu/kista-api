package com.kista.tradingcore.trading.domain.model;

import java.util.UUID;
import com.kista.shared.kernel.StrategyType;

// strategy_cycle.id → strategyId + strategy.type 배치 조회 결과 — admin의 StrategySummaryResponse.from이 응답용으로 옮긴다
public record StrategySummary(
        UUID strategyId,
        StrategyType strategyType
) {
}
