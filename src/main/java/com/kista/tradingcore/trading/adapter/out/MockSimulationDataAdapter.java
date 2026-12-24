package com.kista.tradingcore.trading.adapter.out;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.broker.domain.model.PlacedOrderView;
import com.kista.tradingcore.broker.domain.model.PositionView;
import com.kista.tradingcore.broker.domain.model.StrategyRefLite;
import com.kista.tradingcore.broker.application.port.output.MockSimulationDataPort;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

// MockBrokerAdapter(broker 모듈)가 정의한 MockSimulationDataPort 구현체 — trading Store(OrderStore/
// CyclePositionStore/StrategyStore)를 내부적으로 호출해 broker 소유 뷰 레코드로 매핑한다.
// trading→broker(정상, 유지 방향) 참조만 발생 — broker는 더 이상 trading 타입을 참조하지 않는다.
@Component
@RequiredArgsConstructor
class MockSimulationDataAdapter implements MockSimulationDataPort {

    private final OrderStore orderStore;
    private final CyclePositionStore cyclePositionStore;
    private final StrategyStore strategyStore;

    @Override
    public List<StrategyRefLite> findStrategiesByAccountId(UUID accountId) {
        return strategyStore.findByAccountId(accountId).stream()
                .filter(s -> s.status() != StrategyStatus.ARCHIVED)
                .map(s -> new StrategyRefLite(s.id(), s.ticker()))
                .toList();
    }

    // PLACED만 보면 체결 기록 뒤 중단된 리포트의 재시도나 당일 사이클이 바뀐 전략의 체결이 빠진다. 남의 주문은 리포터가 주문번호로 거른다
    @Override
    public List<PlacedOrderView> findSubmittedOrders(UUID accountId, StrategyTicker ticker, LocalDate tradeDate) {
        return strategyStore.findByAccountIdAndTicker(accountId, ticker).stream()
                .flatMap(s -> orderStore.findByStrategyId(s.id(), tradeDate, tradeDate).stream())
                .filter(o -> o.isBrokerSubmitted() && o.status() != OrderStatus.CANCELLED)
                .map(MockSimulationDataAdapter::toPlacedOrderView)
                .toList();
    }

    @Override
    public Optional<PositionView> findLatestPosition(UUID strategyId) {
        return cyclePositionStore.findLatestOneByStrategyId(strategyId).map(MockSimulationDataAdapter::toPositionView);
    }

    private static PlacedOrderView toPlacedOrderView(Order order) {
        return new PlacedOrderView(order.direction(), order.orderType(),
                order.quantity().intValueExact(), order.price(), order.externalOrderId());
    }

    private static PositionView toPositionView(CyclePosition position) {
        // MOCK은 정수 주식만 거래하므로 소수 보유수량이면 여기서 즉시 실패시킨다
        return new PositionView(position.holdings().intValueExact(), position.avgPrice(), position.deposit());
    }
}
