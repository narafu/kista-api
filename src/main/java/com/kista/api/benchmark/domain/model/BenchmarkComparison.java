package com.kista.api.benchmark.domain.model;

import com.kista.shared.kernel.Currency;

import java.time.LocalDate;
import java.util.List;

public record BenchmarkComparison(
        BenchmarkScope scope,
        StrategyRef strategy,
        Currency investmentCurrency, // 투자 통화 — STRATEGY=전략 계좌 통화, PORTFOLIO=요청 통화
        Benchmark benchmark,
        PerformanceComparisonSummary summary,
        List<BenchmarkPoint> points,
        BenchmarkEmptyReason emptyReason
) {
    public record Benchmark(
            BenchmarkAssetType assetType,
            String regionCode,   // HOUSING 전용, ETF면 null
            String regionName,   // HOUSING 전용, ETF면 null
            String symbol,       // ETF 전용, HOUSING이면 null
            String label,
            LocalDate sourceUpdatedDate
    ) {}

    public Currency benchmarkCurrency() {
        return benchmark.assetType().getCurrency();
    }
}
