package com.kista.tradingcore.stats.adapter.in.web.dto;

import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.stats.domain.model.StatsSummary;
import com.kista.tradingcore.stats.domain.model.StrategyTypeStats;

import java.math.BigDecimal;
import java.util.List;

public record StatsSummaryResponse(
        BigDecimal totalRealizedPnl,
        BigDecimal totalUnrealizedPnl,
        BigDecimal activePrincipal,
        List<StrategyTypeStats> byType,
        int totalActiveCycleCount, // 전략 타입별 진행 중 사이클 수 합계
        List<Currency> availableCurrencies
) {
    public static StatsSummaryResponse from(StatsSummary summary) {
        return new StatsSummaryResponse(summary.totalRealizedPnl(), summary.totalUnrealizedPnl(),
                summary.activePrincipal(),
                summary.byType(),
                summary.byType().stream().mapToInt(StrategyTypeStats::activeCycleCount).sum(),
                summary.availableCurrencies());
    }
}
