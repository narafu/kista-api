package com.kista.api.ops.domain.model;

import com.kista.api.benchmark.domain.model.EtfBenchmarkSymbol;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.NullMarked;

@NullMarked
@Schema(name = "BenchmarkResponse") // 스키마 이름은 kista-ui 생성 타입 계약
public record BenchmarkSettings(
        @Schema(description = "ETF 벤치마크 비교 자산 설정")
        BenchmarkFieldSettings<EtfBenchmarkSymbol> etf
) {
    public BenchmarkSettings {
        Objects.requireNonNull(etf, "etf");
    }

    public static BenchmarkSettings defaults() {
        return new BenchmarkSettings(new BenchmarkFieldSettings<>(
                List.of(EtfBenchmarkSymbol.values()), EtfBenchmarkSymbol.SPY));
    }
}
