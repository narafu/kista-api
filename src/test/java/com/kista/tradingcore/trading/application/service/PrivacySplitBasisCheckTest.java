package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBase;
import com.kista.tradingcore.trading.domain.model.SplitRatio;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

// 비율 1→2, 분할 뒤 전일 종가 50(분할 전 기준 100)
class PrivacySplitBasisCheckTest {

    private static final SplitRatio ONE_TO_TWO = new SplitRatio(BigDecimal.ONE, BigDecimal.TWO);
    private static final BigDecimal CLOSE = new BigDecimal("50");

    private static PrivacyTradeBase base(String cycleStart, int holdings, String avgPrice, String... prices) {
        return new PrivacyTradeBase(UUID.randomUUID(), new BigDecimal(avgPrice), holdings, BigDecimal.ZERO, new BigDecimal(cycleStart),
                Arrays.stream(prices).map(price -> new PrivacyTradeBase.PrivacyTrade(LocalDate.of(2026, 11, 17), StrategyTicker.SOXL,
                        OrderType.LIMIT, OrderDirection.BUY, 1, new BigDecimal(price))).toList());
    }

    private static boolean byPrice(String... prices) {
        return PrivacySplitBasisCheck.matches(base("10000", 0, "0", prices), null, CLOSE, ONE_TO_TWO);
    }

    @Test
    void 가장_가까운_주문_가격이_분할_뒤_종가에_가까우면_맞다() {
        assertThat(byPrice("48", "52", "90")).isTrue();
        assertThat(byPrice("60", "180")).isTrue();
        assertThat(byPrice("96", "104")).isFalse();
    }

    @Test
    void 분할_전_표에_싼_매수가_섞여_있어도_어긋난다() {
        // 65는 분할 뒤 종가(50)에 더 가깝지만, 표에서 종가에 가장 붙은 가격은 분할 전 종가(100) 쪽의 98이다
        assertThat(byPrice("65", "98")).isFalse();
    }

    @Test
    void 두_종가까지_거리가_같으면_어긋난_것으로_본다() {
        assertThat(byPrice("50", "100")).isFalse();
    }

    @Test
    void 같은_사이클이면_평단도_분할_뒤_값이어야_한다() {
        PrivacyTradeBase before = base("10000", 10, "100", "96");

        assertThat(PrivacySplitBasisCheck.matches(base("10000", 10, "98", "48", "52"), before, CLOSE, ONE_TO_TWO)).isFalse();
        assertThat(PrivacySplitBasisCheck.matches(base("10000.00", 20, "49", "48", "52"), before, CLOSE, ONE_TO_TWO)).isTrue();
        assertThat(PrivacySplitBasisCheck.matches(base("10000", 20, "49", "96", "104"), before, CLOSE, ONE_TO_TWO)).isFalse(); // 하나라도 어긋나면
    }

    @Test
    void 직전_표와_비교할_수_없으면_주문_가격만_본다() {
        PrivacyTradeBase current = base("10000", 10, "98", "48", "52");

        assertThat(PrivacySplitBasisCheck.matches(current, null, CLOSE, ONE_TO_TWO)).isTrue();
        assertThat(PrivacySplitBasisCheck.matches(current, base("9000", 10, "100", "96"), CLOSE, ONE_TO_TWO)).isTrue();
        assertThat(PrivacySplitBasisCheck.matches(current, base("10000", 0, "100", "96"), CLOSE, ONE_TO_TWO)).isTrue();
        assertThat(PrivacySplitBasisCheck.matches(base("10000", 0, "98", "48", "52"), base("10000", 10, "100", "96"), CLOSE, ONE_TO_TWO)).isTrue();
    }

    @Test
    void 병합도_같은_기준으로_본다() {
        SplitRatio twoToOne = new SplitRatio(BigDecimal.TWO, BigDecimal.ONE);
        BigDecimal close = new BigDecimal("200");

        assertThat(PrivacySplitBasisCheck.matches(base("10000", 0, "0", "98", "103"), null, close, twoToOne)).isFalse();
        assertThat(PrivacySplitBasisCheck.matches(base("10000", 0, "0", "196", "206"), null, close, twoToOne)).isTrue();
    }
}
