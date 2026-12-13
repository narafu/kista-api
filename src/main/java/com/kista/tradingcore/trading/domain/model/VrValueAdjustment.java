package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.kernel.Currency;

import java.math.BigDecimal;
import java.math.RoundingMode;

// VR 투자금 조정 시 V 갱신 규칙 — 재설정 경로와 사이클 안 조정 경로가 같은 식을 쓴다
public final class VrValueAdjustment {

    private VrValueAdjustment() {}

    // 주식 인출 후 V = V × 남은 수량/기존 수량 — 평가금과 V의 비율(밴드 안 위치)을 유지하고 음수가 되지 않는다
    // currentHoldings는 인출 전 정수 보유(>0), withdrawShares는 1 이상 currentHoldings 이하
    public static BigDecimal afterShareWithdrawal(BigDecimal value, int currentHoldings, int withdrawShares) {
        if (withdrawShares <= 0 || withdrawShares > currentHoldings) {
            throw new IllegalArgumentException("인출 주식 수는 1 이상 보유 수량 이하여야 합니다.");
        }
        return value.multiply(BigDecimal.valueOf(currentHoldings - withdrawShares))
                .divide(BigDecimal.valueOf(currentHoldings), Currency.USD.amountScale(), RoundingMode.HALF_UP);
    }
}
