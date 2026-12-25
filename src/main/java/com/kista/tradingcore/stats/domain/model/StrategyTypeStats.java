package com.kista.tradingcore.stats.domain.model;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;

// 전략 타입별 사이클 성과 집계 — 비율 필드는 종료 사이클이 없으면 null
// 요약 응답의 byType 항목으로 그대로 나간다 — 필드를 바꾸면 API가 바뀐다
@Schema(name = "TypeStats")
@NullMarked // @Nullable이 아닌 컴포넌트는 OpenAPI required
public record StrategyTypeStats(
        String type,                          // 전략 유형
        int closedCycleCount,
        int activeCycleCount,
        @Nullable BigDecimal avgReturnRate,   // 평균 수익률 (scale 4)
        @Nullable BigDecimal avgDurationDays, // 평균 소요일 (scale 1)
        BigDecimal realizedPnl,               // 누적 실현손익 USD
        BigDecimal unrealizedPnl              // 진행 중 미실현 평가손익 USD
) {}
