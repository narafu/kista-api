package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.Quantities;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.math.RoundingMode;

// 최신 포지션에 분할 비율을 적용한 결과
public record SplitConversion(
        BigDecimal holdings,               // 환산 보유 수량 (정수 주)
        @Nullable BigDecimal avgPrice,     // 환산 평단 (holdings=0이면 null)
        @Nullable BigDecimal closingPrice, // 환산 종가
        BigDecimal fraction                // 내림으로 남은 끝수
) {
    public static SplitConversion of(CyclePosition latest, SplitRatio ratio) {
        // 수량은 1주 단위 내림, 버린 몫은 끝수
        BigDecimal exact = ratio.multiply(latest.holdings());
        BigDecimal whole = exact.setScale(0, RoundingMode.DOWN);
        BigDecimal avgPrice = whole.signum() == 0 ? null : convertPrice(latest.avgPrice(), ratio);
        return new SplitConversion(Quantities.normalize(whole), avgPrice,
                convertPrice(latest.closingPrice(), ratio), Quantities.normalize(exact.subtract(whole)));
    }

    // 환산 값을 담은 새 포지션 행 — 예수금·사이클은 그대로
    public CyclePosition toPosition(CyclePosition latest) {
        return new CyclePosition(null, latest.strategyCycleId(), latest.deposit(), closingPrice, avgPrice,
                holdings, null);
    }

    private static @Nullable BigDecimal convertPrice(@Nullable BigDecimal price, SplitRatio ratio) {
        return price == null ? null : Currency.USD.round(ratio.divide(price));
    }
}
