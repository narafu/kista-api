package com.kista.tradingcore.trading.adapter.out;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.broker.domain.model.PlacedOrderView;
import com.kista.tradingcore.broker.domain.model.StrategyRefLite;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.anOrder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MockSimulationDataAdapterTest {

    private static final UUID ACCOUNT_ID = UUID.randomUUID();
    private static final LocalDate DATE = LocalDate.of(2026, 7, 25);

    private final OrderStore orderStore = mock(OrderStore.class);
    private final StrategyStore strategyStore = mock(StrategyStore.class);
    private final MockSimulationDataAdapter adapter =
            new MockSimulationDataAdapter(orderStore, mock(CyclePositionStore.class), strategyStore);

    private final Strategy archived = strategy(StrategyStatus.ARCHIVED);
    private final Strategy active = strategy(StrategyStatus.ACTIVE);

    // 보관 전략이 목록 앞에 있어도 활성 전략 주문이 빠지지 않고, 이미 체결 기록된 주문도 재시도에서 다시 보인다
    @Test
    void 접수_주문은_전략_상태와_체결_기록_여부에_상관없이_돌려주고_취소와_미접수는_뺀다() {
        when(strategyStore.findByAccountIdAndTicker(ACCOUNT_ID, StrategyTicker.SOXL)).thenReturn(List.of(archived, active));
        when(orderStore.findByStrategyId(archived.id(), DATE, DATE)).thenReturn(List.of(order("A", OrderStatus.PLACED)));
        when(orderStore.findByStrategyId(active.id(), DATE, DATE)).thenReturn(List.of(
                order("B", OrderStatus.PLACED), order("C", OrderStatus.FILLED),
                order("D", OrderStatus.CANCELLED), order(null, OrderStatus.PLANNED)));

        assertThat(adapter.findSubmittedOrders(ACCOUNT_ID, StrategyTicker.SOXL, DATE))
                .extracting(PlacedOrderView::externalOrderId).containsExactly("A", "B", "C");
    }

    // 보관 전략의 예수금·보유가 모의 잔고에 합산되지 않는다
    @Test
    void findStrategiesByAccountId_mapsStrategyToStrategyRefLite_보관_전략은_뺀다() {
        when(strategyStore.findByAccountId(ACCOUNT_ID)).thenReturn(List.of(archived, active));

        assertThat(adapter.findStrategiesByAccountId(ACCOUNT_ID))
                .containsExactly(new StrategyRefLite(active.id(), StrategyTicker.SOXL));
    }

    private static Strategy strategy(StrategyStatus status) {
        return aStrategy().id(UUID.randomUUID()).accountId(ACCOUNT_ID).ticker(StrategyTicker.SOXL).status(status).build();
    }

    private static Order order(String externalOrderId, OrderStatus status) {
        return anOrder().accountId(ACCOUNT_ID).orderLeg("BUY_LOC").quantity(BigDecimal.ONE).tradeDate(DATE).status(status).externalOrderId(externalOrderId).build();
    }
}
