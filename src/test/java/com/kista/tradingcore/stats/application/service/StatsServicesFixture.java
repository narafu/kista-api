package com.kista.tradingcore.stats.application.service;

import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.PageQuery;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.stats.domain.model.CyclePerformance;
import com.kista.tradingcore.stats.domain.model.CycleStatusFilter;
import com.kista.tradingcore.stats.domain.model.EquityCurve;
import com.kista.tradingcore.stats.domain.model.StatsSummary;
import com.kista.tradingcore.trading.application.event.StrategyCapitalChangedEvent;
import com.kista.tradingcore.trading.application.event.TradingReportReadyEvent;
import com.kista.tradingcore.trading.application.port.output.CycleCapitalEventPort;
import com.kista.tradingcore.trading.application.port.output.CyclePositionPort;
import com.kista.tradingcore.trading.application.port.output.StrategyCyclePort;
import com.kista.tradingcore.trading.application.port.output.StrategyPort;

import java.time.Clock;
import java.time.LocalDate;
import java.util.UUID;

// 테스트 전용 — 요약·곡선·사이클 성과 서비스와 공용 결과 캐시를 운영 빈 구성과 같게(로더·캐시 한 인스턴스 공유) 묶는다
final class StatsServicesFixture {

    final StatsResultCache cache;
    final CycleLedgerLoader ledgerLoader;
    final StatsSummaryService summary;
    final EquityCurveService equityCurve;
    final CyclePerformanceService cyclePerformance;

    StatsServicesFixture(AccountPort accountPort, StrategyPort strategyPort, StrategyCyclePort strategyCyclePort,
                         CyclePositionPort cyclePositionPort, CycleCapitalEventPort cycleCapitalEventPort, Clock clock) {
        this.cache = new StatsResultCache(clock);
        this.ledgerLoader = new CycleLedgerLoader(accountPort, strategyPort, strategyCyclePort, cycleCapitalEventPort);
        this.summary = new StatsSummaryService(ledgerLoader, cyclePositionPort, cache, clock);
        this.equityCurve = new EquityCurveService(ledgerLoader, cyclePositionPort, cache, clock);
        this.cyclePerformance = new CyclePerformanceService(strategyCyclePort, cyclePositionPort, ledgerLoader, clock);
    }

    StatsSummary getSummary(UUID userId, Currency currency) {
        return summary.getSummary(userId, currency);
    }

    EquityCurve getEquityCurve(UUID userId, Currency currency, StrategyType type, LocalDate from, LocalDate to) {
        return equityCurve.getEquityCurve(userId, currency, type, from, to);
    }

    CursorPage<CyclePerformance> getCyclePerformances(UUID userId, StrategyType type, UUID accountId,
                                                      StrategyTicker ticker, CycleStatusFilter status, PageQuery page) {
        return cyclePerformance.getCyclePerformances(userId, type, accountId, ticker, status, page);
    }

    void onTradingReportReady(TradingReportReadyEvent event) {
        cache.onTradingReportReady(event);
    }

    void onStrategyCapitalChanged(StrategyCapitalChangedEvent event) {
        cache.onStrategyCapitalChanged(event);
    }
}
