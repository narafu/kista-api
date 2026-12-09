package com.kista.api.admin.domain.model;

import com.kista.api.benchmark.domain.model.EtfBenchmarkSymbol;

import java.util.List;
import java.util.Objects;

public record BenchmarkSettings(
        BenchmarkFieldSettings<EtfBenchmarkSymbol> etf // ETF 벤치마크 비교 자산 설정
) {
    public BenchmarkSettings {
        Objects.requireNonNull(etf, "etf");
    }

    public static BenchmarkSettings defaults() {
        return new BenchmarkSettings(new BenchmarkFieldSettings<>(
                List.of(EtfBenchmarkSymbol.values()), EtfBenchmarkSymbol.SPY));
    }
}
