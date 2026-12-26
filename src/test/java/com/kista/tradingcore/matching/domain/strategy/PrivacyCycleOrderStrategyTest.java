package com.kista.tradingcore.matching.domain.strategy;

import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

// 원장 예산을 넘는 PRIVACY 매수 축소 — 비싼 매수부터 넘친 만큼만 줄인다
class PrivacyCycleOrderStrategyTest {

    private final PrivacyCycleOrderStrategy strategy = new PrivacyCycleOrderStrategy(new PrivacyStrategy());

    private static PlannedOrder buy(int quantity, String price) {
        return PlannedOrder.of(LocalDate.of(2026, 6, 29), StrategyTicker.SOXL, OrderType.LIMIT_VWAP, OrderDirection.BUY,
                quantity, new BigDecimal(price), OrderTiming.AT_CLOSE);
    }

    @Test
    void 비싼_매수부터_넘친_금액만큼_줄인다() {
        // 54×50 + 162×49 = 10,638 — 예산 9,800이면 838 초과라 50달러 매수를 17주 줄인다
        List<PlannedOrder> fitted = strategy.fitBuysToBudget(List.of(buy(54, "50"), buy(162, "49")), new BigDecimal("9800"));

        assertThat(fitted).containsExactly(buy(37, "50"), buy(162, "49"));
    }

    @Test
    void 비싼_매수를_다_빼도_모자라면_다음_매수를_줄인다() {
        List<PlannedOrder> fitted = strategy.fitBuysToBudget(List.of(buy(2, "50"), buy(10, "40")), new BigDecimal("150"));

        assertThat(fitted).containsExactly(buy(3, "40"));
    }

    @Test
    void 한_주도_못_사면_빈_목록이다() {
        assertThat(strategy.fitBuysToBudget(List.of(buy(2, "50")), new BigDecimal("49"))).isEmpty();
    }
}
