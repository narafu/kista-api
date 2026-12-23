package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.kernel.StrategyTicker;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StrategyCreationSettingsTest {

    @Test
    void fieldRequiresAllowedDefaultAndSingleValueWhenFixed() {
        assertThatThrownBy(() -> new StrategyFieldSettings<>(true, List.of(10, 20), 30))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("기본값은 허용 값");
        assertThatThrownBy(() -> new StrategyFieldSettings<>(false, List.of(10, 20), 10))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("허용 값이 정확히 하나");
    }

    @Test
    void fixedFieldAppliesDefaultForOmissionAndRejectsExplicitChange() {
        StrategyFieldSettings<String> field = new StrategyFieldSettings<>(false, List.of("SOXL"), "SOXL");

        assertThat(field.resolve(null)).isEqualTo("SOXL");
        assertThatThrownBy(() -> field.resolve("TQQQ"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("기본값만 허용");
    }

    @Test
    void fixedRecurringModeMustBeHold() {
        var ticker = new StrategyFieldSettings<>(false, List.of(StrategyTicker.TQQQ), StrategyTicker.TQQQ);

        for (RecurringMode mode : List.of(RecurringMode.DEPOSIT, RecurringMode.WITHDRAW)) {
            assertThatThrownBy(() -> new StrategyCreationSettings(true, ticker, null,
                    new StrategyFieldSettings<>(false, List.of(mode), mode), null, null))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("HOLD");
        }
    }
}
