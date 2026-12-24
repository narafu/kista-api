package com.kista.tradingcore.trading.adapter.in.web.dto;

import com.kista.tradingcore.trading.domain.model.KindDetail;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyDetail;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static com.kista.tradingcore.support.TradingFixtures.aStrategy;

class TradingCycleResponseTest {

    @Test
    void from_strategyDetail_mapsDivisionCountAndHoldings() {
        Strategy strategy = aStrategy().build();
        StrategyDetail detail = new StrategyDetail(strategy, new BigDecimal("1000"), LocalDate.now(), 0, new KindDetail.Infinite(20, false, null), true, null, null, null);

        TradingCycleResponse response = TradingCycleResponse.from(detail);

        assertThat(response.divisionCount()).isEqualTo(20);
        assertThat(response.currentHoldings()).isZero();
        assertThat(response.cycleInProgress()).isTrue();
    }

    @Test
    void from_strategyDetail_mapsCycleInProgressFalseWhenCycleEnded() {
        Strategy strategy = aStrategy().build();
        StrategyDetail detail = new StrategyDetail(strategy, new BigDecimal("1000"), LocalDate.now(), 0, new KindDetail.Infinite(20, false, null), false, null, null, null);

        TradingCycleResponse response = TradingCycleResponse.from(detail);

        assertThat(response.cycleInProgress()).isFalse();
    }

    @Test
    void from_strategyDetail_mapsStartDate() {
        Strategy strategy = aStrategy().build();
        LocalDate startDate = LocalDate.of(2026, 8, 1);
        StrategyDetail detail = new StrategyDetail(strategy, new BigDecimal("1000"), startDate, 0, new KindDetail.Infinite(20, false, null), true, null, null, null);

        TradingCycleResponse response = TradingCycleResponse.from(detail);

        assertThat(response.startDate()).isEqualTo(startDate);
    }
}
