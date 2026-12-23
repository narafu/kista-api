package com.kista.api.finance.domain.model;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.time.LocalDate;
import java.util.UUID;

// 등록·수정 공용 커맨드 — 컨트롤러가 @RequestBody로 직접 받는다(형식 검증은 여기, 업무 규칙은 서비스·도메인)
@NullMarked
@Schema(name = "FinanceTransactionRequest")
public record FinanceTransactionCommand(
        @Schema(description = "카테고리 ID")
        @NotNull(message = "카테고리는 필수입니다.") UUID categoryId,
        @Schema(description = "거래 날짜 (1900-01-01 ~ 2100-12-31)", example = "2026-08-01")
        @NotNull(message = "거래 날짜는 필수입니다.") @LedgerDate LocalDate transactionDate,
        @Schema(description = "금액 (원화 정수 절대값, 0 이상 1조 미만)", example = "344000")
        @PositiveOrZero(message = "금액은 0 이상이어야 합니다.") @Max(value = FinanceAmount.MAX, message = "금액은 1조 원 미만이어야 합니다.") long amount,
        @Schema(description = "메모 (선택)")
        @Size(max = 255, message = "메모는 255자 이내여야 합니다.") @Nullable String memo
) {}
