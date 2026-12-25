package com.kista.api.benchmark.domain.model;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;

// 벤치마크 비교 요약 — 비교 응답의 summary로 그대로 나간다
@Schema(name = "HousingBenchmarkSummary")
@NullMarked // 패키지에 NullMarked 기본값이 없어 타입에 직접 건다 — @Nullable이 아닌 컴포넌트는 OpenAPI required
public record PerformanceComparisonSummary(
        BigDecimal investmentCumulativeReturn,
        BigDecimal benchmarkCumulativeReturn,
        BigDecimal excessReturn,
        // 비교 구간이 1년(365일) 미만이면 연환산하지 않아 null이 내려간다
        @Nullable BigDecimal investmentAnnualizedReturn,
        @Nullable BigDecimal benchmarkAnnualizedReturn,
        BigDecimal investmentMaxDrawdown,
        BigDecimal benchmarkMaxDrawdown
) {}
