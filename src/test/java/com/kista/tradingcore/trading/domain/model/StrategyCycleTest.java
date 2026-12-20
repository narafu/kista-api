package com.kista.tradingcore.trading.domain.model;

import com.kista.tradingcore.support.TradingFixtures;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class StrategyCycleTest {

    // 시작예정일 당일 거래일은 아직 시작 전 — 다음날부터 시작
    @Test
    void hasStartedBy_isTrueOnlyAfterStartDate() {
        LocalDate startDate = LocalDate.of(2026, 1, 6);
        StrategyCycle cycle = StrategyCycle.start(UUID.randomUUID(), UUID.randomUUID(), BigDecimal.TEN, BigDecimal.TEN, startDate);

        assertThat(cycle.hasStartedBy(startDate.minusDays(1))).isFalse();
        assertThat(cycle.hasStartedBy(startDate)).isFalse();
        assertThat(cycle.hasStartedBy(startDate.plusDays(1))).isTrue();
    }

    // 종료일이 기록돼야 종료 — 진행 중 사이클은 endDate null
    @Test
    void isEnded_isTrueOnlyWhenEndDateRecorded() {
        StrategyCycle open = StrategyCycle.start(UUID.randomUUID(), UUID.randomUUID(), BigDecimal.TEN, BigDecimal.TEN, LocalDate.of(2026, 1, 6));
        StrategyCycle ended = new StrategyCycle(null, open.strategyId(), open.strategyVersionId(), BigDecimal.TEN,
                BigDecimal.ONE, open.startDate(), LocalDate.of(2026, 2, 6), null);

        assertThat(open.isEnded()).isFalse();
        assertThat(ended.isEnded()).isTrue();
    }

    // 통계 종료 판정 — 종료 금액과 종료일이 함께 있어야 종료(한쪽만 있으면 진행 중으로 본다)
    @Test
    void isClosed_requiresBothEndAmountAndEndDate() {
        StrategyCycle open = StrategyCycle.start(UUID.randomUUID(), UUID.randomUUID(), BigDecimal.TEN, BigDecimal.TEN, LocalDate.of(2026, 1, 6));
        StrategyCycle closed = new StrategyCycle(null, open.strategyId(), open.strategyVersionId(), BigDecimal.TEN,
                BigDecimal.ONE, open.startDate(), LocalDate.of(2026, 2, 6), null);
        StrategyCycle dateOnly = new StrategyCycle(null, open.strategyId(), open.strategyVersionId(), BigDecimal.TEN,
                null, open.startDate(), LocalDate.of(2026, 2, 6), null);

        assertThat(open.isClosed()).isFalse();
        assertThat(closed.isClosed()).isTrue();
        assertThat(dateOnly.isClosed()).isFalse();
    }

    // 재투자 0% 다음 시드 — 수익이면 시작 금액(이익은 쓰지 않는 현금), 손실이면 원장, 시작 금액 0이면 원장 전액
    @Test
    void nextSeed_reinvestNone_keepsStartOnProfit_ledgerOnLoss_ledgerWhenStartZero() {
        LocalDate d = LocalDate.of(2026, 1, 6);
        StrategyCycle normal = StrategyCycle.start(UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("1000.00"), new BigDecimal("1000.00"), d);
        StrategyCycle zero = StrategyCycle.start(UUID.randomUUID(), UUID.randomUUID(), new BigDecimal("0.00"), new BigDecimal("1000.00"), d);

        assertThat(normal.nextSeed(TradingFixtures.REINVEST_NONE, new BigDecimal("1500.00"))).isEqualByComparingTo("1000.00");
        assertThat(normal.nextSeed(TradingFixtures.REINVEST_NONE, new BigDecimal("800.00"))).isEqualByComparingTo("800.00");
        assertThat(zero.nextSeed(TradingFixtures.REINVEST_NONE, new BigDecimal("300.00"))).isEqualByComparingTo("300.00");
    }
}
