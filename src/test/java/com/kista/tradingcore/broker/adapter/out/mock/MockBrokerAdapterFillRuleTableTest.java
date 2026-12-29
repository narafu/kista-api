package com.kista.tradingcore.broker.adapter.out.mock;

import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.application.port.output.MockSimulationDataPort;
import com.kista.tradingcore.broker.domain.model.BrokerAccountRef;
import com.kista.tradingcore.broker.domain.model.BrokerCandle;
import com.kista.tradingcore.broker.domain.model.Execution;
import com.kista.tradingcore.broker.domain.model.PlacedOrderView;
import com.kista.tradingcore.broker.domain.model.StrategyRefLite;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.support.FillRuleTable;
import com.kista.tradingcore.support.FillRuleTable.FillCase;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

// 체결 규칙 공용 표(FillRuleTable)를 모의계좌 MockBrokerAdapter.getExecutions에 건다 — 짝은 FillSimulatorFillRuleTableTest
class MockBrokerAdapterFillRuleTableTest {

    private static final UUID ACCOUNT_ID = UUID.randomUUID();
    private static final UUID STRATEGY_ID = UUID.randomUUID();
    private static final UUID CYCLE_ID = UUID.randomUUID();
    private static final BrokerAccountRef ACCOUNT = new BrokerAccountRef(ACCOUNT_ID, "key", "secret",
            "12345678", null, Broker.MOCK);
    private static final LocalDate TRADE_DATE = LocalDate.of(2026, 7, 25); // KST 거래일
    private static final LocalDate US_SESSION = LocalDate.of(2026, 7, 24); // 그 미국 세션일

    static List<FillCase> cases() {
        return FillRuleTable.CASES;
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("cases")
    @DisplayName("공용 체결 표 — 모의계좌")
    void getExecutionsFollowsSharedTable(FillCase c) {
        MarketDataClient marketData = mock(MarketDataClient.class);
        MarketCalendarPort calendar = mock(MarketCalendarPort.class);
        MockSimulationDataPort data = mock(MockSimulationDataPort.class);
        when(data.findStrategiesByAccountId(ACCOUNT_ID)).thenReturn(List.of(new StrategyRefLite(STRATEGY_ID, StrategyTicker.TQQQ)));
        when(data.findActiveCycleId(STRATEGY_ID)).thenReturn(CYCLE_ID);
        when(data.findPlacedOrders(CYCLE_ID, TRADE_DATE)).thenReturn(List.of(
                new PlacedOrderView(c.direction(), c.type(), FillRuleTable.QUANTITY, c.limit(), "MOCK-T1")));
        when(calendar.usSessionDateOf(TRADE_DATE)).thenReturn(US_SESSION);
        when(marketData.confirmedBars(List.of(StrategyTicker.TQQQ), US_SESSION)).thenReturn(Map.of(StrategyTicker.TQQQ,
                new BrokerCandle(US_SESSION, c.open(), c.high(), c.low(), c.close(), 1L)));

        List<Execution> executions = new MockBrokerAdapter(marketData, calendar, data)
                .getExecutions(TRADE_DATE, TRADE_DATE, StrategyTicker.TQQQ, ACCOUNT);

        if (c.mockFill() == null) {
            assertThat(executions).isEmpty();
            return;
        }
        assertThat(executions).singleElement().satisfies(e -> {
            assertThat(e.price()).isEqualByComparingTo(c.mockFill());
            assertThat(e.quantity()).isEqualTo(FillRuleTable.QUANTITY);
            assertThat(e.direction()).isEqualTo(c.direction());
            assertThat(e.externalOrderId()).isEqualTo("MOCK-T1");
        });
    }
}
