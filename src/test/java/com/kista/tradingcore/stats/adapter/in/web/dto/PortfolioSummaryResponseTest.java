package com.kista.tradingcore.stats.adapter.in.web.dto;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.broker.domain.model.PresentBalanceResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

// 계좌 상세 화면이 읽는 세 값(예수금 달러·원화, 평가금)을 고정한다 — 응답을 줄여도 현재가가 모두 있으면 값이 같아야 한다
@DisplayName("PortfolioSummaryResponse 화면 값")
class PortfolioSummaryResponseTest {

    @Test
    @DisplayName("현재가가 모두 있으면 평가금은 종목별 금액을 달러 자릿수로 반올림한 뒤 더한 값이다")
    void summary_keepsDepositsAndRoundsEachPositionBeforeSum() {
        // 1주 × 10.005 → 10.01, 1주 × 20.005 → 20.01 — 합한 뒤 반올림하면 30.01이라 순서가 드러난다
        PresentBalanceResult balance = PresentBalanceResult.aggregateToss(List.of(
                        new PresentBalanceResult.TossHolding(StrategyTicker.SOXL, 1, new BigDecimal("9"), new BigDecimal("10.005")),
                        new PresentBalanceResult.TossHolding(StrategyTicker.TQQQ, 1, new BigDecimal("19"), new BigDecimal("20.005"))),
                new BigDecimal("7926.03"), new BigDecimal("123456"), new BigDecimal("1450"));

        PortfolioSummaryResponse.SummaryDto summary = PortfolioSummaryResponse.from(balance).summary();

        assertThat(summary.deposit()).isEqualByComparingTo("7926.03");
        assertThat(summary.depositKrw()).isEqualByComparingTo("123456");
        assertThat(summary.posEvalUsd()).isEqualByComparingTo("30.02");
    }

    @Test
    @DisplayName("보유가 없으면 평가금은 0이다")
    void summary_noHoldings_zeroEvaluation() {
        PresentBalanceResult balance = PresentBalanceResult.aggregateToss(List.of(),
                new BigDecimal("500.00"), BigDecimal.ZERO, BigDecimal.ZERO);

        PortfolioSummaryResponse.SummaryDto summary = PortfolioSummaryResponse.from(balance).summary();

        assertThat(summary.deposit()).isEqualByComparingTo("500.00");
        assertThat(summary.depositKrw()).isEqualByComparingTo("0");
        assertThat(summary.posEvalUsd()).isEqualByComparingTo("0");
    }
}
