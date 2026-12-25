package com.kista.tradingcore.trading.domain.creation;

import com.kista.tradingcore.trading.domain.model.FieldRejectedException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("VrRampValidator 밴드 폭 범위")
class VrBandWidthLimitTest {

    private static final VrRampParams RAMP = new VrRampParams(
            10, 52, 26, 15, new BigDecimal("0.75"), 52, 26, new BigDecimal("0.50"));

    @ParameterizedTest
    @ValueSource(strings = {"100", "100.00", "150"})
    @DisplayName("100 이상이면 매수 기준선이 0 이하가 되므로 거절한다")
    void bandWidth_atOrAbove100_rejected(String bandWidth) {
        assertThatThrownBy(() -> VrRampValidator.validateRampParams(2, new BigDecimal(bandWidth), RAMP))
                .isInstanceOfSatisfying(FieldRejectedException.class, e -> assertThat(e.field()).isEqualTo("bandWidth"));
    }

    @Test
    void bandWidth_below100_accepted() {
        assertThatCode(() -> VrRampValidator.validateRampParams(2, new BigDecimal("99.99"), RAMP)).doesNotThrowAnyException();
    }
}
