package com.kista.api.benchmark.domain.model;

import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.trading.domain.model.StrategyCycleSeedType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.stats.domain.model.InvestmentPoint;
import com.kista.tradingcore.stats.domain.model.InvestmentPointsResult;
import com.kista.tradingcore.trading.domain.model.Strategy;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static com.kista.tradingcore.support.TradingFixtures.aStrategy;

class InvestmentSeriesTest {

    @Test
    void 전략_시리즈는_필드와_전략_참조를_그대로_옮긴다() {
        UUID strategyId = UUID.randomUUID();
        Strategy strategy = aStrategy()
                .id(strategyId)
                .type(StrategyType.VR)
                .ticker(StrategyTicker.TQQQ)
                .cycleSeedType(StrategyCycleSeedType.values()[0])
                .build();
        List<InvestmentPoint> points = List.of(
                new InvestmentPoint(LocalDate.of(2026, 1, 1), new BigDecimal("1.10"), new BigDecimal("0.10")),
                new InvestmentPoint(LocalDate.of(2026, 2, 1), new BigDecimal("1.25"), new BigDecimal("0.05")));
        InvestmentPointsResult result = new InvestmentPointsResult(points,
                LocalDate.of(2026, 1, 5), LocalDate.of(2026, 2, 20), strategy, Currency.KRW);

        InvestmentSeries series = InvestmentSeries.from(result);

        assertThat(series.points()).hasSize(2);
        assertThat(series.points().get(0).baseDate()).isEqualTo(LocalDate.of(2026, 1, 1));
        assertThat(series.points().get(0).investmentIndex()).isEqualByComparingTo("1.10");
        assertThat(series.points().get(0).periodReturn()).isEqualByComparingTo("0.10");
        assertThat(series.points().get(1).baseDate()).isEqualTo(LocalDate.of(2026, 2, 1));
        assertThat(series.points().get(1).investmentIndex()).isEqualByComparingTo("1.25");
        assertThat(series.points().get(1).periodReturn()).isEqualByComparingTo("0.05");
        assertThat(series.effectiveFrom()).isEqualTo(LocalDate.of(2026, 1, 5));
        assertThat(series.effectiveTo()).isEqualTo(LocalDate.of(2026, 2, 20));
        assertThat(series.currency()).isEqualTo(Currency.KRW);
        assertThat(series.selectedStrategy())
                .isEqualTo(new StrategyRef(strategyId, StrategyType.VR, StrategyTicker.TQQQ, Currency.KRW));
    }

    @Test
    void 전략이_없으면_selectedStrategy는_null이다() {
        InvestmentPointsResult result = new InvestmentPointsResult(List.of(),
                LocalDate.of(2026, 3, 1), LocalDate.of(2026, 3, 31), null, Currency.USD);

        InvestmentSeries series = InvestmentSeries.from(result);

        assertThat(series.selectedStrategy()).isNull();
        assertThat(series.points()).isEmpty();
        assertThat(series.currency()).isEqualTo(Currency.USD);
    }
}
