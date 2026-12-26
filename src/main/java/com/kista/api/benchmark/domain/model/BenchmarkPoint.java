package com.kista.api.benchmark.domain.model;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.time.LocalDate;

// 벤치마크 비교 시점 — 비교 응답의 points로 그대로 나간다
@Schema(name = "HousingBenchmarkPoint")
@NullMarked // 패키지에 NullMarked 기본값이 없어 타입에 직접 건다 — @Nullable이 아닌 컴포넌트는 OpenAPI required
public record BenchmarkPoint(
        LocalDate baseDate,
        BigDecimal investmentIndex,
        BigDecimal benchmarkIndex,
        @Nullable BigDecimal investmentPeriodReturn,
        @Nullable BigDecimal benchmarkPeriodReturn
) {}
