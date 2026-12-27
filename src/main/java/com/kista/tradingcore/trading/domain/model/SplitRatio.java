package com.kista.tradingcore.trading.domain.model;

import java.math.BigDecimal;
import java.math.RoundingMode;

// 주식분할 비율 — 기존 from주가 to주가 된다(to < from이면 병합)
public record SplitRatio(
        BigDecimal from, // 분할 전 주식 수
        BigDecimal to    // 분할 후 주식 수
) {
    // 나눗셈 중간 자릿수
    private static final int DIVIDE_SCALE = 10;

    public SplitRatio {
        if (from.signum() <= 0 || to.signum() <= 0 || from.compareTo(to) == 0) {
            throw new IllegalArgumentException("분할 비율은 서로 다른 양수여야 합니다.");
        }
    }

    // 가격 환산: price × from ÷ to
    public BigDecimal divide(BigDecimal price) {
        return price.multiply(from).divide(to, DIVIDE_SCALE, RoundingMode.HALF_UP);
    }

    // 수량 환산: quantity × to ÷ from — 곱셈 먼저라 나누어떨어지면 정확, 아니면 버림이라 내림 결과가 올라가지 않는다
    public BigDecimal multiply(BigDecimal quantity) {
        return quantity.multiply(to).divide(from, DIVIDE_SCALE, RoundingMode.DOWN);
    }

    // 병합 여부
    public boolean isReverse() {
        return to.compareTo(from) < 0;
    }
}
