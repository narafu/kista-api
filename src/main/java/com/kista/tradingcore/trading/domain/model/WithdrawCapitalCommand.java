package com.kista.tradingcore.trading.domain.model;

import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;

// 진행 중 사이클 투자금 인출 인바운드 파라미터 — 비VR은 amount 필수, VR은 amount·shares 중 최소 하나
public record WithdrawCapitalCommand(
        @Nullable BigDecimal amount, // 인출할 예수금 (USD, 0보다 커야 함)
        @Nullable Integer shares     // 인출할 주식 수 (VR 전용 — 보유 수량 이내)
) {
}
