package com.kista.tradingcore.stats.application.service;

import com.kista.tradingcore.stats.domain.backtest.BacktestPoint;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class BacktestSummariesTest {

    private static final LocalDate DAY = LocalDate.of(2025, 3, 3);

    private static BacktestPoint point(int offset, String asset, String principal) {
        return new BacktestPoint(DAY.plusDays(offset), new BigDecimal(asset), new BigDecimal(principal));
    }

    @Test
    @DisplayName("투자지수 — 자산 0에서 입금으로 시작해도 입금은 수익으로 세지 않는다")
    void investmentIndicesIgnoreDepositsFromZero() {
        // 0 → 100 입금(수익 0) → +10% → 100 추가 입금 뒤 변동 없음
        List<BacktestPoint> points = List.of(
                point(0, "0", "0"),
                point(1, "100", "100"),
                point(2, "110", "100"),
                point(3, "210", "200"));

        List<BigDecimal> indices = BacktestSummaries.investmentIndices(points);

        assertThat(indices).extracting(BigDecimal::doubleValue).containsExactly(100.0, 100.0, 110.0, 110.0);
    }

    @Test
    @DisplayName("투자지수 — 중간 입금은 흐름으로 빼고 그 뒤 손익만 지수에 반영한다")
    void investmentIndicesExcludeFlows() {
        List<BacktestPoint> points = List.of(
                point(0, "1000", "1000"),
                point(1, "1100", "1000"),
                point(2, "1650", "1500"),  // 500 입금 → 1100+500=1600 대비 +3.125%
                point(3, "1320", "1500"));

        List<BigDecimal> indices = BacktestSummaries.investmentIndices(points);

        assertThat(indices.get(1)).isEqualByComparingTo("110");
        assertThat(indices.get(2)).isEqualByComparingTo("113.4375");
        assertThat(indices.get(3)).isEqualByComparingTo("90.75");
    }

    @Test
    @DisplayName("투자지수 — 자산 0 뒤 적립은 지수를 튀게 하지 않는다")
    void investmentIndicesAfterZeroAsset() {
        List<BacktestPoint> points = List.of(
                point(0, "100", "100"),
                point(1, "0", "0"),     // 전액 인출
                point(2, "50", "50"),   // 50 적립(수익 0)
                point(3, "55", "50"));

        List<BigDecimal> indices = BacktestSummaries.investmentIndices(points);

        assertThat(indices).extracting(BigDecimal::doubleValue).containsExactly(100.0, 100.0, 100.0, 110.0);
    }
}
