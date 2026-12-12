package com.kista.tradingcore.trading.domain.model;

import com.kista.tradingcore.trading.domain.creation.VrRampInput;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class ReconfigureVrCommandTest {

    @Test
    void nullRamp_defaultsToNone() {
        ReconfigureVrCommand c = new ReconfigureVrCommand(new BigDecimal("15"), 2, 100, null);
        assertThat(c.vrRamp()).isEqualTo(VrRampInput.NONE);
        assertThat(c.bandWidth()).isEqualByComparingTo("15");
        assertThat(c.intervalWeeks()).isEqualTo(2);
        assertThat(c.recurringAmount()).isEqualTo(100);
    }
}
