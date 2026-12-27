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

    // DB 컬럼 numeric(12,4)의 소수 자릿수
    private static final int MAX_SCALE = 4;

    public SplitRatio {
        // 조용한 반올림으로 다시 읽을 수 없는 비율이 저장되지 않게 거절한다
        if (from.stripTrailingZeros().scale() > MAX_SCALE || to.stripTrailingZeros().scale() > MAX_SCALE) {
            throw new IllegalArgumentException("분할 비율은 소수 넷째 자리까지만 입력할 수 있습니다.");
        }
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

    // 분할 전 가격을 나누면 분할 뒤 기준이 되는 값(분할 후 ÷ 분할 전 주식 수)
    public BigDecimal priceDivisor() {
        return multiply(BigDecimal.ONE);
    }

    // 표기가 달라도 같은 비율인지(2:3 = 1:1.5)
    public boolean isSameAs(SplitRatio other) {
        return from.multiply(other.to).compareTo(other.from.multiply(to)) == 0;
    }

    // 병합 여부
    public boolean isReverse() {
        return to.compareTo(from) < 0;
    }
}
