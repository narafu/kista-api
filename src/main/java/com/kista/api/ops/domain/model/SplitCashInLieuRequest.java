package com.kista.api.ops.domain.model;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.jspecify.annotations.NullMarked;

import java.math.BigDecimal;

// 끝수 대금 기록 — PATCH /api/admin/stock-splits/{id}/applications/{strategyId}/cash-in-lieu body
@NullMarked // 패키지에 NullMarked 기본값이 없어 타입에 직접 건다
public record SplitCashInLieuRequest(
        @Schema(description = "입금된 끝수 대금 (USD)", example = "12.34")
        @NotNull(message = "끝수 대금은 필수입니다.") @Positive(message = "끝수 대금은 0보다 커야 합니다.")
        @Digits(integer = 13, fraction = 2, message = "끝수 대금은 정수 13자리, 소수 2자리 이내여야 합니다.") BigDecimal amount
) {}
