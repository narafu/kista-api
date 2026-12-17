package com.kista.tradingcore.trading.adapter.in.web.dto;

import com.kista.tradingcore.trading.domain.model.CycleRestartInput;
import com.kista.tradingcore.trading.domain.model.Strategy;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import com.kista.shared.kernel.StrategyType;

class TradingCycleRequestTest {

    @Test
    void omittedDivisionCountAndRecurringAmountStayNull() {
        TradingCycleRequest request = new TradingCycleRequest(
                StrategyType.INFINITE, null, null, null, null, null,
                null, null, null, null, null,
                null, null, null, null, null, null, null, null,
                null, null, null);

        assertThat(request.toRegisterCommand().divisionCount()).isNull();
        assertThat(request.toRegisterCommand().cycleRestart().isEmpty()).isTrue(); // 기본값은 서비스가 정한다
        assertThat(request.toRegisterCommand().recurringAmount()).isNull();
    }

    @Test
    void cycleRestartFieldsArePassedThroughAsIs() {
        TradingCycleRequest request = new TradingCycleRequest(
                StrategyType.INFINITE, null, null, true, 50, null,
                null, null, null, null, null,
                null, null, null, null, null, null, null, null,
                null, null, null);

        assertThat(request.toRegisterCommand().cycleRestart()).isEqualTo(new CycleRestartInput(true, 50));
        assertThat(request.toUpdateCommand().cycleRestart()).isEqualTo(new CycleRestartInput(true, 50));
    }

    @Test
    void scheduledStartDateIsPassedThroughToRegisterCommand() {
        LocalDate scheduledStartDate = LocalDate.of(2026, 8, 1);
        TradingCycleRequest request = new TradingCycleRequest(
                StrategyType.INFINITE, null, null, null, null, null,
                null, null, null, null, null,
                null, null, null, null, null, null, null, null,
                scheduledStartDate, null, null);

        assertThat(request.toRegisterCommand().scheduledStartDate()).isEqualTo(scheduledStartDate);
    }

    @Test
    void initialVrValueIsPassedThroughToRegisterCommand() {
        TradingCycleRequest request = new TradingCycleRequest(
                StrategyType.VR, null, null, null, null, null,
                null, null, null, null, null,
                null, null, null, null, null, null, null, null,
                null, new BigDecimal("5000.00"), null);

        assertThat(request.toRegisterCommand().initialVrValue()).isEqualByComparingTo("5000.00");
    }
}
