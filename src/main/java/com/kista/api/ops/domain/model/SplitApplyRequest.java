package com.kista.api.ops.domain.model;

import com.kista.tradingcore.trading.domain.model.ApplySplitCommand;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

// 전략 하나에 주식분할 반영 — POST /api/admin/stock-splits/{id}/applications body. 정수 주·평단과 보유의 짝은 trading-core가 본다
@NullMarked // 패키지에 NullMarked 기본값이 없어 타입에 직접 건다
public record SplitApplyRequest(
        @Schema(description = "대상 전략 ID")
        @NotNull(message = "대상 전략은 필수입니다.") UUID strategyId,
        @Schema(description = "화면이 본 반영 전 값 (조회 응답의 before 그대로). 최신 원장과 다르면 400")
        @NotNull(message = "화면이 본 반영 전 값은 필수입니다.") @Valid SplitLedgerValues expectedBefore,
        @Schema(description = "화면이 본, 마감 리포트 없이 닫을 거래일 (조회 응답의 closedTradeDates 그대로, 없으면 빈 배열). 다시 계산한 목록과 다르면 400")
        @NotNull(message = "리포트 없이 닫을 거래일 목록은 필수입니다. 없으면 빈 목록이어야 합니다.")
        List<@NotNull(message = "거래일은 비울 수 없습니다.") LocalDate> expectedClosedTradeDates,
        @Schema(description = "반영할 보유 수량 (0 이상의 정수)", example = "234")
        @NotNull(message = "보유 수량은 필수입니다.") @PositiveOrZero(message = "보유 수량은 0 이상이어야 합니다.")
        @Digits(integer = 12, fraction = 8, message = "보유 수량은 정수 12자리 이내여야 합니다.") BigDecimal holdings,
        @Schema(description = "반영할 평단가 (USD, 보유가 0이면 null)", example = "50.01")
        @Positive(message = "평단은 0보다 커야 합니다.") @Digits(integer = 10, fraction = 2, message = "평단은 정수 10자리, 소수 2자리 이내여야 합니다.") @Nullable BigDecimal avgPrice,
        @Schema(description = "반영할 종가 (USD, 원장에 종가가 없으면 null)", example = "55.00")
        @Positive(message = "종가는 0보다 커야 합니다.") @Digits(integer = 10, fraction = 2, message = "종가는 정수 10자리, 소수 2자리 이내여야 합니다.") @Nullable BigDecimal closingPrice,
        @Schema(description = "끝수 대금 (USD, 아직 모르면 null)", example = "12.34")
        @Positive(message = "끝수 대금은 0보다 커야 합니다.") @Digits(integer = 13, fraction = 2, message = "끝수 대금은 정수 13자리, 소수 2자리 이내여야 합니다.") @Nullable BigDecimal cashInLieu,
        @Schema(description = "사유. 계산값과 다르거나 조회 응답에 reasonRequiredMessage가 있으면 필수")
        @Size(max = 500, message = "사유는 500자 이내여야 합니다.")
        @Pattern(regexp = "[^\\x00]*", message = "사유에 사용할 수 없는 문자가 있습니다.") // NUL은 감사 기록(jsonb)에 저장할 수 없다
        @Nullable String reason
) {
    // trading-core 서비스 입력으로 변환
    public ApplySplitCommand toCommand() {
        return new ApplySplitCommand(strategyId, expectedBefore.toValues(), expectedClosedTradeDates, holdings, avgPrice, closingPrice, cashInLieu, reason);
    }
}
