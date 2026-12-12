package com.kista.tradingcore.trading.domain.model;

import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;

// 진행 중 사이클 투자금 인출 인바운드 파라미터 — 전 전략 amount·shares 중 최소 하나
public record WithdrawCapitalCommand(
        @Nullable BigDecimal amount, // 인출할 예수금 (USD, 0보다 커야 함)
        @Nullable Integer shares     // 인출할 주식 수 (보유 수량 − 체결 전 매도 주문 수량 이내)
) {
    // 인출 주식 수 — 미지정이면 0
    public int sharesOrZero() {
        return shares != null ? shares : 0;
    }
}
