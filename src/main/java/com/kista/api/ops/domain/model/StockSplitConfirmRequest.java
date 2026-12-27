package com.kista.api.ops.domain.model;

import com.kista.tradingcore.trading.domain.model.ConfirmSplitCommand;
import com.kista.tradingcore.trading.domain.model.SplitRatio;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import org.jspecify.annotations.NullMarked;

import java.math.BigDecimal;
import java.time.LocalDate;

// 관리자 주식분할 날짜·비율 확정 — PATCH /api/admin/stock-splits/{id} body
@NullMarked // 패키지에 NullMarked 기본값이 없어 타입에 직접 건다
public record StockSplitConfirmRequest(
        @Schema(description = "분할일 (미국 세션일)", example = "2026-11-16")
        @NotNull(message = "분할일은 필수입니다.") LocalDate exDate,
        @Schema(description = "분할 전 주식 수 (소수 4자리까지). 1주가 2주로 나뉘면 1", example = "1")
        @NotNull(message = "이전 수량은 필수입니다.") @Positive(message = "이전 수량은 0보다 커야 합니다.")
        @Digits(integer = 8, fraction = 4, message = "이전 수량은 정수 8자리, 소수 4자리 이내여야 합니다.") BigDecimal fromQuantity,
        @Schema(description = "분할 후 주식 수 (소수 4자리까지, 이전 수량과 달라야 함). 1주가 2주로 나뉘면 2", example = "2")
        @NotNull(message = "이후 수량은 필수입니다.") @Positive(message = "이후 수량은 0보다 커야 합니다.")
        @Digits(integer = 8, fraction = 4, message = "이후 수량은 정수 8자리, 소수 4자리 이내여야 합니다.") BigDecimal toQuantity
) {
    // trading-core 서비스 입력으로 변환 — 비율이 같으면 SplitRatio가 거절한다
    public ConfirmSplitCommand toCommand() {
        return new ConfirmSplitCommand(exDate, new SplitRatio(fromQuantity, toQuantity));
    }
}
