package com.kista.tradingcore.trading.adapter.in.web.dto;

import com.kista.tradingcore.trading.domain.model.InjectCapitalCommand;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Positive;

import java.math.BigDecimal;
import org.jspecify.annotations.Nullable;

// 진행 중 사이클 투자금 추가 요청 — 예수금·주식 중 최소 하나 필수(서비스에서 검증), 주식은 수량·단가 동시 지정
public record CapitalInjectionRequest(
        @Schema(description = "추가할 예수금 (USD, null=추가 없음)", example = "500.00")
        @Positive(message = "추가 예수금은 0보다 커야 합니다.") @Digits(integer = 13, fraction = 2, message = "추가 예수금은 정수 13자리, 소수 2자리 이내여야 합니다.") @Nullable BigDecimal depositAmount,
        @Schema(description = "추가할 주식 수 (null=추가 없음)", example = "10")
        @Positive(message = "추가할 주식 수는 0보다 커야 합니다.") @Nullable Integer shares,
        @Schema(description = "추가할 주식의 매수단가 — 무한매수·DCA 필수, VR·PRIVACY는 비우면 현재가 (단독 지정 불가)", example = "45.50")
        @Positive(message = "매수 단가는 0보다 커야 합니다.") @Nullable BigDecimal sharePrice
) {
    public InjectCapitalCommand toCommand() {
        return new InjectCapitalCommand(depositAmount, shares, sharePrice);
    }
}
