package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import com.kista.tradingcore.trading.application.port.output.CycleCapitalEventPort;
import com.kista.tradingcore.trading.application.port.output.CyclePositionInfiniteDetailPort;
import com.kista.tradingcore.trading.application.port.output.CyclePositionPort;
import com.kista.tradingcore.trading.application.port.output.OrderPort;
import com.kista.tradingcore.trading.application.port.output.StrategyCycleVrPort;
import com.kista.tradingcore.trading.application.port.output.StrategyInfiniteDetailPort;
import com.kista.tradingcore.trading.application.port.output.StrategyVrDetailPort;
import com.kista.tradingcore.trading.application.service.kind.StrategyKinds;
import com.kista.tradingcore.trading.application.service.kind.dca.DcaKind;
import com.kista.tradingcore.trading.application.service.kind.infinite.InfiniteKind;
import com.kista.tradingcore.trading.application.service.kind.privacy.PrivacyKind;
import com.kista.tradingcore.trading.application.service.kind.vr.VrKind;

import java.util.List;

// 테스트용 CycleOrderComputer 조립 — 종류 핸들러 4개를 포트 목으로 만들어 끼운다
final class TestCycleOrderComputers {

    private TestCycleOrderComputers() {
    }

    static StrategyKinds kinds(CyclePositionPort cyclePositionPort,
                               CyclePositionInfiniteDetailPort cyclePositionInfiniteDetailPort,
                               StrategyInfiniteDetailPort strategyInfiniteDetailPort,
                               StrategyCycleVrPort strategyCycleVrPort, StrategyVrDetailPort strategyVrDetailPort,
                               OrderPort orderPort, MarketDataClient alpaca, MarketCalendarPort marketCalendarPort,
                               CycleCapitalEventPort cycleCapitalEventPort) {
        return new StrategyKinds(List.of(
                new InfiniteKind(cyclePositionPort, cyclePositionInfiniteDetailPort, strategyInfiniteDetailPort,
                        orderPort, alpaca, marketCalendarPort),
                new VrKind(strategyCycleVrPort, strategyVrDetailPort, orderPort, cyclePositionPort,
                        cycleCapitalEventPort, marketCalendarPort,
                        org.mockito.Mockito.mock(com.kista.tradingcore.trading.application.port.output.StrategyCyclePort.class), null), // 최초 사이클 없음 → 롤오버 사이클 규칙
                new PrivacyKind(),
                new DcaKind(null, null, null, null)));
    }

    static CycleOrderComputer create(CycleOrderStrategies strategies, CyclePositionPort cyclePositionPort,
                                     CyclePositionInfiniteDetailPort cyclePositionInfiniteDetailPort,
                                     StrategyInfiniteDetailPort strategyInfiniteDetailPort,
                                     StrategyCycleVrPort strategyCycleVrPort, StrategyVrDetailPort strategyVrDetailPort,
                                     OrderPort orderPort, MarketDataClient alpaca, MarketCalendarPort marketCalendarPort,
                                     CycleCapitalEventPort cycleCapitalEventPort) {
        return new CycleOrderComputer(strategies, kinds(cyclePositionPort, cyclePositionInfiniteDetailPort,
                strategyInfiniteDetailPort, strategyCycleVrPort, strategyVrDetailPort, orderPort, alpaca,
                marketCalendarPort, cycleCapitalEventPort));
    }
}
