package com.kista.tradingcore.broker.domain.model;

import com.kista.shared.kernel.StrategyTicker;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("PresentBalanceResult 단위 테스트")
class PresentBalanceResultTest {

    @Test
    @DisplayName("평가금은 종목별 현재가 × 수량을 달러 자릿수로 반올림한 뒤 더한다")
    void evaluationUsd_roundsEachItemBeforeSum() {
        // 3 × 10.005 = 30.015 → 30.02, 1 × 20.005 → 20.01 → 50.03 (합한 뒤 반올림하면 50.02)
        PresentBalanceResult result = new PresentBalanceResult(List.of(
                new PresentBalanceResult.Item(StrategyTicker.SOXL, 3, new BigDecimal("10.005")),
                new PresentBalanceResult.Item(StrategyTicker.TQQQ, 1, new BigDecimal("20.005"))),
                BigDecimal.ZERO, BigDecimal.ZERO);

        assertThat(result.evaluationUsd()).isEqualByComparingTo("50.03");
    }

    @Test
    @DisplayName("보유가 없으면 평가금은 0")
    void evaluationUsd_noHoldings_zero() {
        PresentBalanceResult result = new PresentBalanceResult(List.of(), new BigDecimal("500"), new BigDecimal("70000"));

        assertThat(result.evaluationUsd()).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("현재가를 모르는 종목이 하나라도 있으면 평가금은 null — 일부만 더한 값을 내리지 않는다")
    void evaluationUsd_somePriceMissing_null() {
        PresentBalanceResult result = new PresentBalanceResult(List.of(
                new PresentBalanceResult.Item(StrategyTicker.SOXL, 3, new BigDecimal("10")),
                new PresentBalanceResult.Item(StrategyTicker.TQQQ, 2, null)),
                new BigDecimal("100"), BigDecimal.ZERO);

        assertThat(result.evaluationUsd()).isNull();
        // 보유 수량은 현재가와 무관하게 남는다
        assertThat(result.items()).extracting(PresentBalanceResult.Item::holdings).containsExactly(3, 2);
    }

    @Test
    @DisplayName("모든 종목의 현재가를 모르면 평가금은 null")
    void evaluationUsd_allPricesMissing_null() {
        PresentBalanceResult result = new PresentBalanceResult(List.of(
                new PresentBalanceResult.Item(StrategyTicker.SOXL, 3, null)),
                new BigDecimal("100"), BigDecimal.ZERO);

        assertThat(result.evaluationUsd()).isNull();
    }

    @Test
    @DisplayName("예수금은 통화별로 그대로 두고 통화 자릿수로만 맞춘다")
    void deposits_keptPerCurrencyAndRounded() {
        PresentBalanceResult result = new PresentBalanceResult(List.of(), new BigDecimal("1000.005"), new BigDecimal("140000.4"));

        assertThat(result.depositUsd()).isEqualByComparingTo("1000.01");
        assertThat(result.depositKrw()).isEqualByComparingTo("140000");
    }
}
