package com.kista.tradingcore.trading.adapter.in.web.dto;

import com.kista.tradingcore.trading.domain.model.ReconfigureVrCommand;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

// 동작 보존: vr-config 투자금 필드와 capital-* 요청이 같은 재설정 명령 — 같은 명령이 같은 VrReconfigureService.reconfigure로 들어가므로 원장 결과도 같다
class CapitalRequestVrEquivalenceTest {

    private static VrConfigRequest vrConfig(Integer injectShares, BigDecimal injectSharePrice, BigDecimal injectDeposit,
                                            Integer withdrawShares, BigDecimal withdrawDeposit) {
        return new VrConfigRequest(null, null, null, null, null, null, null, null, null, null, null,
                injectShares, injectSharePrice, injectDeposit, withdrawShares, withdrawDeposit);
    }

    @Test
    void injection_matches_vr_config() {
        assertThat(vrConfig(10, new BigDecimal("45.50"), new BigDecimal("500.00"), null, null).toCommand())
                .isEqualTo(ReconfigureVrCommand.ofInjection(
                        new CapitalInjectionRequest(new BigDecimal("500.00"), 10, new BigDecimal("45.50")).toCommand()));
    }

    @Test
    void withdrawal_matches_vr_config() {
        assertThat(vrConfig(null, null, null, 5, new BigDecimal("200.00")).toCommand())
                .isEqualTo(ReconfigureVrCommand.ofWithdrawal(new CapitalWithdrawalRequest(new BigDecimal("200.00"), 5).toCommand()));
    }

    @Test
    void withdrawal_shares_only_matches_vr_config() {
        assertThat(vrConfig(null, null, null, 5, null).toCommand())
                .isEqualTo(ReconfigureVrCommand.ofWithdrawal(new CapitalWithdrawalRequest(null, 5).toCommand()));
    }

    @Test
    void withdrawal_amount_only_matches_vr_config() {
        assertThat(vrConfig(null, null, null, null, new BigDecimal("200.00")).toCommand())
                .isEqualTo(ReconfigureVrCommand.ofWithdrawal(new CapitalWithdrawalRequest(new BigDecimal("200.00"), null).toCommand()));
    }
}
