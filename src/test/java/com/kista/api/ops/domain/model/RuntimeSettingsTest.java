package com.kista.api.ops.domain.model;

import com.kista.api.benchmark.domain.model.EtfBenchmarkSymbol;
import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.broker.domain.model.BrokerSettings;
import com.kista.tradingcore.trading.domain.model.RecurringMode;
import com.kista.tradingcore.trading.domain.model.StrategyCreationSettings;
import com.kista.tradingcore.trading.domain.model.StrategyFieldSettings;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RuntimeSettingsTest {

    private static final RuntimeSettings DEFAULTS = RuntimeSettings.defaults();

    @Test
    void defaultsPreserveCurrentRuntimeBehavior() {
        assertThat(DEFAULTS.approvalRequired()).isTrue();
        assertThat(DEFAULTS.benchmarks()).isEqualTo(BenchmarkSettings.defaults());
        assertThat(DEFAULTS.brokers()).containsOnlyKeys(Broker.values());
        assertThat(DEFAULTS.brokers().entrySet()).allMatch(e -> (e.getKey() == Broker.MERITZ) != e.getValue().enabled()); // MERITZ만 기본 비활성
        assertThat(DEFAULTS.strategies()).containsOnlyKeys(StrategyType.values());
        assertThat(DEFAULTS.strategies().entrySet()).allMatch(e -> e.getValue().enabled() == (e.getKey() != StrategyType.DCA)); // DCA만 기본 비활성
        assertThat(DEFAULTS.strategy(StrategyType.INFINITE).divisionCount())
                .isEqualTo(new StrategyFieldSettings<>(true, List.of(20, 30, 40), 20));
        assertThat(DEFAULTS.strategy(StrategyType.INFINITE).ticker().allowedValues())
                .containsExactly(StrategyTicker.MAGX, StrategyTicker.USD, StrategyTicker.TQQQ, StrategyTicker.SOXL);
        assertThat(DEFAULTS.strategy(StrategyType.PRIVACY).ticker())
                .isEqualTo(new StrategyFieldSettings<>(false, List.of(StrategyTicker.SOXL), StrategyTicker.SOXL));
        assertThat(DEFAULTS.strategy(StrategyType.VR).recurringMode().defaultValue()).isEqualTo(RecurringMode.HOLD);
        assertThat(DEFAULTS.strategy(StrategyType.DCA).ticker())
                .isEqualTo(new StrategyFieldSettings<>(true, List.of(StrategyTicker.UPRO, StrategyTicker.QLD, StrategyTicker.BITO, StrategyTicker.EETH), StrategyTicker.UPRO));
        assertThat(DEFAULTS.strategy(StrategyType.DCA).divisionCount()).isNull();
    }

    @Test
    void nullBenchmarksFallBackToDefaults() {
        RuntimeSettings settings = new RuntimeSettings(DEFAULTS.auth(), DEFAULTS.brokers(), DEFAULTS.strategies(), null);

        assertThat(settings.benchmarks()).isEqualTo(BenchmarkSettings.defaults());
    }

    @Test
    void withBenchmarksReplacesOnlyBenchmarks() {
        BenchmarkSettings custom = new BenchmarkSettings(new BenchmarkFieldSettings<>(List.of(EtfBenchmarkSymbol.IBIT), EtfBenchmarkSymbol.IBIT));

        RuntimeSettings replaced = DEFAULTS.withBenchmarks(custom);

        assertThat(replaced.benchmarks()).isEqualTo(custom);
        assertThat(replaced.withBenchmarks(DEFAULTS.benchmarks())).isEqualTo(DEFAULTS);
    }

    @Test
    void rejectsMissingKnownBrokerOrStrategyKeys() {
        assertThatThrownBy(() -> new RuntimeSettings(DEFAULTS.auth(),
                Map.of(Broker.TOSS, new BrokerSettings(true)), DEFAULTS.strategies(), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("broker");
        assertThatThrownBy(() -> new RuntimeSettings(DEFAULTS.auth(), DEFAULTS.brokers(),
                Map.of(StrategyType.INFINITE, DEFAULTS.strategy(StrategyType.INFINITE)), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("strategy");
    }

    @Test
    void rejects_ticker_outside_capability() {
        Map<StrategyType, StrategyCreationSettings> strategies = new EnumMap<>(DEFAULTS.strategies());
        strategies.put(StrategyType.INFINITE, new StrategyCreationSettings(true,
                new StrategyFieldSettings<>(true, List.of(StrategyTicker.SOXL, StrategyTicker.UPRO), StrategyTicker.SOXL),
                DEFAULTS.strategy(StrategyType.INFINITE).divisionCount(), null, null, null));

        assertThatThrownBy(() -> new RuntimeSettings(DEFAULTS.auth(), DEFAULTS.brokers(), strategies, null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("INFINITE");
    }
}
