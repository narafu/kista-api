package com.kista.tradingcore.trading.adapter.in.web.dto;

import com.kista.tradingcore.trading.domain.model.WithdrawCapitalCommand;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Positive;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;

// 진행 중 사이클 투자금 인출 요청 — 비VR은 예수금(USD) 필수, VR은 예수금·주식 수 중 최소 하나(서비스가 검증)
public record CapitalWithdrawalRequest(
        @Schema(description = "인출할 예수금 (USD, 0보다 커야 함) — amount·shares 중 최소 하나", example = "500.00")
        @Positive(message = "인출 금액은 0보다 커야 합니다.") @Digits(integer = 13, fraction = 2, message = "인출 금액은 정수 13자리, 소수 2자리 이내여야 합니다.") @Nullable BigDecimal amount,
        @Schema(description = "인출할 주식 수 (보유 수량 − 체결 전 매도 주문 수량 이내, 원금은 평단 기준으로 줄어든다. VR은 1주 이상 남겨야 함)", example = "5")
        @Positive(message = "인출할 주식 수는 0보다 커야 합니다.") @Nullable Integer shares
) {
    public WithdrawCapitalCommand toCommand() {
        return new WithdrawCapitalCommand(amount, shares);
    }
}
