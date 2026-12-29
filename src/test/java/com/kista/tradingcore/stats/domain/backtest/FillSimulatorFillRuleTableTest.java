package com.kista.tradingcore.stats.domain.backtest;

import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.tradingcore.stats.domain.model.DailyCandle;
import com.kista.tradingcore.support.FillRuleTable;
import com.kista.tradingcore.support.FillRuleTable.FillCase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

// 체결 규칙 공용 표(FillRuleTable)를 백테스트 FillSimulator.simulate에 건다 — 짝은 MockBrokerAdapterFillRuleTableTest
class FillSimulatorFillRuleTableTest {

    private static final LocalDate SESSION = LocalDate.of(2026, 7, 24);

    static List<FillCase> cases() {
        return FillRuleTable.CASES;
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    @DisplayName("공용 체결 표 — 백테스트")
    void simulateFollowsSharedTable(FillCase c) {
        PlannedOrder order = PlannedOrder.of(SESSION, StrategyTicker.TQQQ, c.type(), c.direction(), FillRuleTable.QUANTITY, c.limit());
        DailyCandle candle = new DailyCandle(SESSION, c.open(), c.high(), c.low(), c.close());

        List<SimulatedFill> fills = FillSimulator.simulate(List.of(order), candle);

        if (c.backtestFill() == null) {
            assertThat(fills).isEmpty();
            return;
        }
        assertThat(fills).singleElement().satisfies(f -> {
            assertThat(f.price()).isEqualByComparingTo(c.backtestFill());
            assertThat(f.shares()).isEqualTo(FillRuleTable.QUANTITY);
            assertThat(f.direction()).isEqualTo(c.direction());
        });
    }

    @Test
    @DisplayName("공용 체결 표 — 두 구현이 다른 행은 알려진 두 건뿐이다")
    void divergentRowsAreOnlyTheKnownOnes() {
        assertThat(FillRuleTable.CASES.stream().filter(FillCase::divergent).map(FillCase::name))
                .containsExactly(
                        "[불일치] MOC 매수 종가>캡 — 백테스트 미체결, 모의계좌 종가 체결",
                        "[불일치] MOO 매수 지정가 0 — 백테스트 시가 체결, 모의계좌 미체결");
        assertThat(FillRuleTable.CASES.stream().filter(c -> c.name().startsWith("[불일치]")).count()).isEqualTo(2);
    }

    @Test
    @DisplayName("공용 체결 표 — LIMIT_VWAP을 뺀 모든 주문 유형의 매수·매도가 있다")
    void tableCoversEveryOrderTypeAndDirection() {
        EnumSet<OrderType> expected = EnumSet.allOf(OrderType.class);
        expected.remove(OrderType.LIMIT_VWAP);
        var covered = FillRuleTable.CASES.stream()
                .collect(Collectors.groupingBy(FillCase::type, Collectors.mapping(FillCase::direction, Collectors.toSet())));

        assertThat(covered.keySet()).containsExactlyInAnyOrderElementsOf(expected);
        assertThat(covered.values()).allSatisfy(directions -> assertThat(directions).hasSize(2));
    }
}
