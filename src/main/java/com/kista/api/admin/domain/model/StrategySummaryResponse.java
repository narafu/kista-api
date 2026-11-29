package com.kista.api.admin.domain.model;

import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.trading.domain.model.StrategySummary;

import java.util.UUID;
import org.jspecify.annotations.NullMarked;

// 사이클 ID 기준 전략 요약 — strategy_cycle.id → strategyId + strategy.type 배치 조회 결과
@NullMarked // 패키지에 NullMarked 기본값이 없어 타입에 직접 건다
public record StrategySummaryResponse(
        UUID strategyId,            // 전략 ID
        StrategyType strategyType   // 전략 종류
) {
    // 도메인 StrategySummary → 응답용 요약
    public static StrategySummaryResponse from(StrategySummary s) {
        return new StrategySummaryResponse(s.strategyId(), s.strategyType());
    }
}
