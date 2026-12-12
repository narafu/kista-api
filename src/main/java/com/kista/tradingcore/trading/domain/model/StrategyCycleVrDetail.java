package com.kista.tradingcore.trading.domain.model;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.function.LongSupplier;

// VR 사이클 상세 — strategy_cycle_vr 테이블과 매핑 (사이클 시작 시 스냅샷)
public record StrategyCycleVrDetail(
        UUID strategyCycleId,    // FK → strategy_cycle.id
        BigDecimal value,        // 사이클 시작 시 V값 (실력 기준선)
        int gradient,            // 사이클에 고정된 G (StrategyVrDetail.gradientAt() 스냅샷)
        BigDecimal poolLimitRate, // 사이클에 고정된 pool 상한 비율(gradientAt/poolLimitRateAt 스냅샷)
        Long rampWeeks           // 사이클 시작 시점의 일정상 램프 경과 주수(최초 사이클 0, 롤오버마다 +intervalWeeks) — null: 컬럼 도입 전 이미지가 만든 사이클
) {

    // 램프 주수 — 기록이 없으면(배포 사이 직전 이미지가 만든 사이클) fallback으로 옛 계산을 쓴다
    public long rampWeeksOr(LongSupplier fallback) {
        return rampWeeks != null ? rampWeeks : fallback.getAsLong();
    }
}
