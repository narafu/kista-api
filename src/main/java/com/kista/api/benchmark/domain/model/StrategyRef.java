package com.kista.api.benchmark.domain.model;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;

import java.util.UUID;

// InvestmentSeries.selectedStrategy와 BenchmarkComparison.strategy가
// 공유하는 최소 전략 투영 — 벤치마크 비교 화면이 실제로 쓰는 id/type/ticker 3필드만 담는다(통화는 InvestmentSeries.currency).
// trading-core Strategy에서 InvestmentSeries.from()이 매핑한다.
public record StrategyRef(
        UUID id,
        StrategyType type,
        StrategyTicker ticker
) {}
