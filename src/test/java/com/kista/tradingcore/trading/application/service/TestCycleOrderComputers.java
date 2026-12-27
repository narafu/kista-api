package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StockSplitStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.application.service.kind.StrategyKinds;
import com.kista.tradingcore.trading.application.service.kind.dca.DcaKind;
import com.kista.tradingcore.trading.application.service.kind.infinite.InfiniteKind;
import com.kista.tradingcore.trading.application.service.kind.privacy.PrivacyKind;
import com.kista.tradingcore.trading.application.service.kind.vr.VrKind;

import java.util.List;

import static org.mockito.Mockito.mock;

// 테스트용 CycleOrderComputer 조립 — 종류 핸들러 4개를 포트 목으로 만들어 끼운다
final class TestCycleOrderComputers {

    private TestCycleOrderComputers() {
    }

    static StrategyKinds kinds(CyclePositionStore cyclePositionStore, StrategyStore strategyStore,
                               StrategyCycleStore strategyCycleStore, OrderStore orderStore,
                               MarketDataClient alpaca, MarketCalendarPort marketCalendarPort) {
        return kinds(cyclePositionStore, strategyStore, strategyCycleStore, orderStore, alpaca, marketCalendarPort, mock(StockSplitStore.class)); // 분할 없음
    }

    private static StrategyKinds kinds(CyclePositionStore cyclePositionStore, StrategyStore strategyStore,
                                       StrategyCycleStore strategyCycleStore, OrderStore orderStore,
                                       MarketDataClient alpaca, MarketCalendarPort marketCalendarPort, StockSplitStore splitStore) {
        return new StrategyKinds(List.of(
                new InfiniteKind(cyclePositionStore, strategyStore, orderStore, alpaca, splitStore, marketCalendarPort),
                new VrKind(strategyCycleStore, strategyStore, orderStore, cyclePositionStore, marketCalendarPort, null), // 최초 사이클 없음 → 롤오버 사이클 규칙
                new PrivacyKind(),
                new DcaKind(null, null, null, null)));
    }

    static CycleOrderComputer create(CycleOrderStrategies strategies, CyclePositionStore cyclePositionStore,
                                     StrategyStore strategyStore, StrategyCycleStore strategyCycleStore,
                                     OrderStore orderStore, MarketDataClient alpaca, MarketCalendarPort marketCalendarPort) {
        return create(strategies, cyclePositionStore, strategyStore, strategyCycleStore, orderStore, alpaca, marketCalendarPort, mock(StockSplitStore.class));
    }

    static CycleOrderComputer create(CycleOrderStrategies strategies, CyclePositionStore cyclePositionStore,
                                     StrategyStore strategyStore, StrategyCycleStore strategyCycleStore,
                                     OrderStore orderStore, MarketDataClient alpaca, MarketCalendarPort marketCalendarPort, StockSplitStore splitStore) {
        return new CycleOrderComputer(strategies,
                kinds(cyclePositionStore, strategyStore, strategyCycleStore, orderStore, alpaca, marketCalendarPort, splitStore));
    }
}
