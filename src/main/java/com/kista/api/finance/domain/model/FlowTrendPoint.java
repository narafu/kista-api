package com.kista.api.finance.domain.model;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;

import java.util.List;
import java.util.UUID;

// 추이 버킷 하나(응답 겸용)
@NullMarked
@Schema(name = "FlowTrendPoint")
public record FlowTrendPoint(
        @Schema(description = "월간 yyyy-MM, 연간 yyyy", example = "2026-08")
        String period,
        @Schema(description = "버킷 합계 (원화 정수)", example = "1500000")
        long amount,
        @Schema(description = "루트(L1) 카테고리별 합계 — 금액 있는 루트만, 정렬순서 순")
        List<RootAmount> byCategory
) {

    @Schema(name = "FlowTrendRootAmount")
    public record RootAmount(
            @Schema(description = "루트 카테고리 ID")
            UUID categoryId,
            @Schema(description = "합계 (원화 정수)")
            long amount
    ) {}
}
