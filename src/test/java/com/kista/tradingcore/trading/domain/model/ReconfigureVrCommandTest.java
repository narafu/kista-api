package com.kista.tradingcore.trading.domain.model;

import com.kista.tradingcore.trading.domain.creation.VrRampInput;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class ReconfigureVrCommandTest {

    @Test
    void ofInjection_maps_inject_fields_only() {
        ReconfigureVrCommand c = ReconfigureVrCommand.ofInjection(new InjectCapitalCommand(new BigDecimal("500"), 10, new BigDecimal("45.50")));
        assertThat(c).isEqualTo(new ReconfigureVrCommand(null, null, null, null, 10, new BigDecimal("45.50"), new BigDecimal("500"), null, null));
        assertThat(c.vrRamp()).isEqualTo(VrRampInput.NONE);
    }

    @Test
    void ofWithdrawal_maps_withdraw_fields_only() {
        ReconfigureVrCommand c = ReconfigureVrCommand.ofWithdrawal(new WithdrawCapitalCommand(new BigDecimal("200"), 5));
        assertThat(c).isEqualTo(new ReconfigureVrCommand(null, null, null, null, null, null, null, 5, new BigDecimal("200")));
        assertThat(c.vrRamp()).isEqualTo(VrRampInput.NONE);
    }
}
