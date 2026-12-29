package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.adapter.out.persistence.TradingBatchRunStore;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.TradingBatchJob;
import com.kista.tradingcore.trading.domain.model.TradingBatchPhase;
import com.kista.tradingcore.trading.domain.model.TradingBatchStep;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.List;

// 마감 배치 리포트 대상 판정 SSOT — 정지 전략은 증권사 접수 주문이 있을 때만 리포트(CQ-25), 활성은 전략 주문이 있거나 리포트가 상태를 넘기는 전략이면
final class CloseReportScope {

    // 변경 거절은 마감 리포트(TradingBatchStep.REPORT_DELAY, 마감 20분 뒤)보다 이만큼 앞서 시작한다 — 먼저 시작한 변경이 리포트 전에 커밋될 여유(decisions.md 3절).
    // 마감 전 접수 마감(PLACEMENT_MARGIN)과는 뜻이 달라 따로 둔다
    static final Duration REJECT_LEAD_BEFORE_REPORT = Duration.ofMinutes(10);

    private CloseReportScope() {}

    // 창 거절 로직(CapitalLedgerService·ManualTradeCorrectionService·StrategyUpdateWriter·StockSplitService 끝수 대금)의 공통 판정 — 마감 10분 뒤(리포트 10분 전)부터 리포트 마커 전까지 거절한다.
    // 그보다 앞선 변경은 리포트(마감 20분 뒤)가 최신 포지션을 다시 읽어 반영한다. 휴장은 보수적으로 종일 보호하고 미적재 예외는 전파한다
    static boolean inReportWindow(Strategy strategy, Clock clock, TradingBatchRunStore batchRunStore, OrderStore orderStore,
                                  MarketCalendarPort calendar) {
        ZonedDateTime now = ZonedDateTime.now(clock).withZoneSameInstant(TimeZones.KST);
        // 지난 거래일 리포트가 안 끝났으면 그날 체결이 원장에 없고, 재리포트(TradingBatchScheduler)가 언제든 최신 행 위에 append한다
        if (batchRunStore.hasUnreportedBefore(now.toLocalDate(), strategy.id())) {
            return true;
        }
        var session = calendar.findSession(now.toLocalDate());
        if (session.isPresent() && now.toInstant().isBefore(rejectFrom(session.get().closeAt()))) {
            return false;
        }
        return awaitsReportToday(strategy, clock, batchRunStore, orderStore);
    }

    // 변경 거절 시작 = 리포트 시각 − 여유 = 마감 10분 뒤
    private static Instant rejectFrom(Instant closeAt) {
        return closeAt.plus(TradingBatchStep.REPORT_DELAY).minus(REJECT_LEAD_BEFORE_REPORT);
    }

    // 오늘(KST) 리포트가 아직 원장을 쓸 전략인지
    static boolean awaitsReportToday(Strategy strategy, Clock clock, TradingBatchRunStore batchRunStore, OrderStore orderStore) {
        LocalDate today = Instant.now(clock).atZone(TimeZones.KST).toLocalDate();
        if (batchRunStore.isReported(today, strategy.id())) {
            return false;
        }
        // 주문 0건이어도 리포트하는 전략은 마감 배치가 리포트를 남겨 둔 동안(PLACED)만 막는다 — 휴장일, 접수가 중단된 날, 배치가 끝난 뒤 등록한 전략은 기다릴 리포트가 없다
        // 끝난 사이클의 주문은 세지 않는다 — 당일 전량 인출 뒤 연 새 사이클은 오늘 리포트 대상이 아니라 마커가 남지 않아, 세면 자정까지 막힌다
        return awaitsCloseReport(strategy, orderStore.findCurrentLedgerOrders(strategy.id(), today))
                || reportsWithoutOrders(strategy) && batchRunStore.findPhase(TradingBatchJob.CLOSE, today)
                        .filter(phase -> phase == TradingBatchPhase.PLACED).isPresent();
    }

    // 주문 0건이어도 리포트해야 하는 활성 전략 — 정지 전략은 0체결 스냅샷을 남기지 않게 제외
    static boolean reportsWithoutOrders(Strategy strategy) {
        return strategy.isActive() && strategy.type().capability().advancesStateOnReport();
    }

    // 수동 보정 행(UNKNOWN_LEG)은 전략 주문이 아니므로 제외
    static boolean awaitsCloseReport(Strategy strategy, List<Order> todayOrders) {
        boolean paused = !strategy.isActive();
        return todayOrders.stream()
                .filter(Order::isStrategyOrder)
                .anyMatch(o -> !paused || o.externalOrderId() != null);
    }
}
