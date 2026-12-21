package com.kista.api.finance.adapter.in.web.dto;

import org.jspecify.annotations.Nullable;
import com.kista.api.finance.domain.model.FinanceBudgetCommand;
import io.swagger.v3.oas.annotations.media.Schema;
import com.kista.api.finance.domain.model.FinanceAmount;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

import java.time.LocalDate;
import java.util.UUID;

// 등록·수정 공용
public record FinanceBudgetRequest(
        @Schema(description = "카테고리 ID")
        @NotNull(message = "카테고리는 필수입니다.") UUID categoryId,
        @Schema(description = "적용 시작일 (월 1일만, 1900-01-01 ~ 2100-12-31)", example = "2026-01-01")
        @NotNull(message = "적용 시작일은 필수입니다.") @LedgerDate LocalDate applyStartDate,
        @Schema(description = "적용 종료일 (월 말일만, null이면 무기한, 2100-12-31까지)", example = "2026-12-31")
        @LedgerDate @Nullable LocalDate applyEndDate,
        @Schema(description = "월 할당 예산 (원화 정수, 0 초과 1조 미만)", example = "350000")
        @Positive(message = "월 할당 예산은 0보다 커야 합니다.") @Max(value = FinanceAmount.MAX, message = "금액은 1조 원 미만이어야 합니다.") long amount
) {
    public FinanceBudgetCommand toCommand() {
        return new FinanceBudgetCommand(categoryId, applyStartDate, applyEndDate, amount);
    }
}
