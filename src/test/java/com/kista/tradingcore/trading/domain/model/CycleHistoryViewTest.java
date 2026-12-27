package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class CycleHistoryViewTest {

    private static CyclePositionHistoryEntry entry(String deposit) {
        return new CyclePositionHistoryEntry(UUID.randomUUID(), UUID.randomUUID(), StrategyTicker.UPRO, StrategyType.DCA,
                new BigDecimal(deposit), new BigDecimal("0.55"), new BigDecimal("0.53"), new BigDecimal("10"), Instant.now(), false);
    }

    @Test
    void of_krw_roundsDepositOnly() {
        CycleHistoryView r = CycleHistoryView.of(entry("12345.67"), Currency.KRW);

        assertThat(r.deposit()).hasToString("12346");
        assertThat(r.closingPrice()).hasToString("0.55");
        assertThat(r.avgPrice()).hasToString("0.53");
        assertThat(r.holdings()).isEqualByComparingTo("10");
    }

    @Test
    void of_usd_keepsScale2() {
        assertThat(CycleHistoryView.of(entry("100.50"), Currency.USD).deposit()).hasToString("100.50");
    }
}
