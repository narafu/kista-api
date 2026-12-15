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
    @DisplayName("연쇄 지수 — 자산 0에서 입금으로 시작해도 입금은 수익으로 세지 않는다")
    void chainLinkedIgnoresDepositsFromZero() {
        // 0 → 100 입금(수익 0) → +10% → 100 추가 입금 뒤 변동 없음
        List<BacktestPoint> points = List.of(
                point(0, "0", "0"),
                point(1, "100", "100"),
                point(2, "110", "100"),
                point(3, "210", "200"));

        List<BigDecimal> indices = BacktestSummaries.chainLinkedIndices(points);

        assertThat(indices).extracting(BigDecimal::doubleValue).containsExactly(100.0, 100.0, 110.0, 110.0);
    }

    @Test
    @DisplayName("연쇄 지수 — 자산이 계속 양수면 기존 투자지수와 같다")
    void chainLinkedMatchesInvestmentIndicesWhenPositive() {
        List<BacktestPoint> points = List.of(
                point(0, "1000", "1000"),
                point(1, "1100", "1000"),
                point(2, "1650", "1500"),
                point(3, "1320", "1500"));

        List<BigDecimal> chained = BacktestSummaries.chainLinkedIndices(points);
        List<BigDecimal> rebased = BacktestSummaries.investmentIndices(points);

        for (int i = 0; i < points.size(); i++) {
            assertThat(chained.get(i)).isEqualByComparingTo(rebased.get(i));
        }
    }
}
