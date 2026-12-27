package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.kernel.Quantities;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;

// 환산 전후 비교용 포지션 값
public record SplitValues(
        BigDecimal holdings,              // 보유 수량
        @Nullable BigDecimal avgPrice,    // 평단
        @Nullable BigDecimal closingPrice // 종가
) {
    public SplitValues {
        holdings = Quantities.normalize(holdings); // 꼬리 0·지수 표기 제거
    }
}
