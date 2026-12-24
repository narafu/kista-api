package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.adapter.out.persistence.TradingBatchRunStore;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.domain.model.MarketSessionTimes;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.TradingBatchJob;
import com.kista.tradingcore.trading.domain.model.TradingBatchPhase;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;

import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class CloseReportScopeTest {

    private static Strategy strategy(StrategyStatus status) {
        return aStrategy().type(StrategyType.PRIVACY).status(status).build();
    }

    private static Order order(String leg, String externalOrderId) {
        Order o = mock(Order.class);
        when(o.isStrategyOrder()).thenReturn(!Order.UNKNOWN_LEG.equals(leg)); // 서비스는 orderLeg 대신 술어로 판정
        when(o.externalOrderId()).thenReturn(externalOrderId);
        return o;
    }

    @Test
    void active_anyStrategyOrder() {
        assertThat(CloseReportScope.awaitsCloseReport(strategy(StrategyStatus.ACTIVE), List.of(order("LOC_BUY", null)))).isTrue();
        assertThat(CloseReportScope.awaitsCloseReport(strategy(StrategyStatus.ACTIVE), List.of(order(Order.UNKNOWN_LEG, "E1")))).isFalse();
        assertThat(CloseReportScope.awaitsCloseReport(strategy(StrategyStatus.ACTIVE), List.of())).isFalse();
    }

    @Test
    void paused_onlyPlacedStrategyOrder() {
        assertThat(CloseReportScope.awaitsCloseReport(strategy(StrategyStatus.PAUSED), List.of(order("LOC_BUY", null)))).isFalse();
        assertThat(CloseReportScope.awaitsCloseReport(strategy(StrategyStatus.PAUSED), List.of(order(Order.UNKNOWN_LEG, "E1")))).isFalse();
        assertThat(CloseReportScope.awaitsCloseReport(strategy(StrategyStatus.PAUSED), List.of(order("LOC_BUY", "E1")))).isTrue();
    }

    // 비DST 1월: postClose = 06:10 KST. 2026-01-05 거래일
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final LocalDate TODAY = LocalDate.of(2026, 1, 5);
    private static final Clock BEFORE_POST_CLOSE = Clock.fixed(Instant.parse("2026-01-04T20:00:00Z"), KST); // 05:00 KST
    private static final Clock AFTER_POST_CLOSE = Clock.fixed(Instant.parse("2026-01-04T22:00:00Z"), KST);  // 07:00 KST

    // 2026-01-05 KST 거래일 = 미국 정규장 23:30~06:00 KST
    private static MarketCalendarPort regularCalendar() {
        MarketCalendarPort calendar = mock(MarketCalendarPort.class);
        when(calendar.findSession(TODAY)).thenReturn(Optional.of(new MarketSessionTimes(
                Instant.parse("2026-01-04T14:30:00Z"), Instant.parse("2026-01-04T21:00:00Z"))));
        return calendar;
    }

    @Test
    void inReportWindow_beforePostClose_false() {
        TradingBatchRunStore batchRunStore = mock(TradingBatchRunStore.class);
        OrderStore orderStore = mock(OrderStore.class);
        MarketCalendarPort calendar = mock(MarketCalendarPort.class);
        when(calendar.findSession(TODAY)).thenReturn(Optional.of(new MarketSessionTimes(
                Instant.parse("2026-01-04T14:30:00Z"), Instant.parse("2026-01-04T21:00:00Z"))));

        assertThat(CloseReportScope.inReportWindow(strategy(StrategyStatus.ACTIVE), BEFORE_POST_CLOSE, batchRunStore, orderStore, calendar)).isFalse();
        verifyNoInteractions(orderStore);
    }

    @Test
    void inReportWindow_reportMarked_false() {
        Strategy s = strategy(StrategyStatus.ACTIVE);
        TradingBatchRunStore batchRunStore = mock(TradingBatchRunStore.class);
        OrderStore orderStore = mock(OrderStore.class);
        when(batchRunStore.isReported(TODAY, s.id())).thenReturn(true);

        assertThat(CloseReportScope.inReportWindow(s, AFTER_POST_CLOSE, batchRunStore, orderStore, regularCalendar())).isFalse();
        verifyNoInteractions(orderStore);
    }

    @Test
    void inReportWindow_delegatesToAwaitsCloseReport() {
        Strategy s = strategy(StrategyStatus.ACTIVE);
        TradingBatchRunStore batchRunStore = mock(TradingBatchRunStore.class);
        OrderStore orderStore = mock(OrderStore.class);
        when(batchRunStore.isReported(TODAY, s.id())).thenReturn(false);
        Order locBuy = order("LOC_BUY", null);
        when(orderStore.findByStrategyId(s.id(), TODAY, TODAY)).thenReturn(List.of(locBuy));
        assertThat(CloseReportScope.inReportWindow(s, AFTER_POST_CLOSE, batchRunStore, orderStore, regularCalendar())).isTrue();

        when(orderStore.findByStrategyId(s.id(), TODAY, TODAY)).thenReturn(List.of());
        assertThat(CloseReportScope.inReportWindow(s, AFTER_POST_CLOSE, batchRunStore, orderStore, regularCalendar())).isFalse();
    }

    @Test
    void earlyCloseWindowStartsAtActualPostCloseAndEndsAtMarker() {
        Strategy s = strategy(StrategyStatus.ACTIVE);
        TradingBatchRunStore batch = mock(TradingBatchRunStore.class);
        OrderStore orders = mock(OrderStore.class);
        MarketCalendarPort calendar = mock(MarketCalendarPort.class);
        Instant close = Instant.parse("2026-01-04T18:00:00Z"); // 03:00 KST
        when(calendar.findSession(TODAY)).thenReturn(Optional.of(new MarketSessionTimes(close.minusSeconds(12600), close)));
        Order locBuy = order("LOC_BUY", null);
        when(orders.findByStrategyId(s.id(), TODAY, TODAY)).thenReturn(List.of(locBuy));
        Clock before = Clock.fixed(close.plusSeconds(599), KST);
        Clock at = Clock.fixed(close.plusSeconds(600), KST);
        assertThat(CloseReportScope.inReportWindow(s, before, batch, orders, calendar)).isFalse();
        assertThat(CloseReportScope.inReportWindow(s, at, batch, orders, calendar)).isTrue();
        when(batch.isReported(TODAY, s.id())).thenReturn(true);
        assertThat(CloseReportScope.inReportWindow(s, at, batch, orders, calendar)).isFalse();
    }

    @Test
    void holidayAndMissingDataNeverAllowUnprotectedLedgerMutation() {
        Strategy s = strategy(StrategyStatus.ACTIVE);
        TradingBatchRunStore batch = mock(TradingBatchRunStore.class);
        OrderStore orders = mock(OrderStore.class);
        MarketCalendarPort calendar = mock(MarketCalendarPort.class);
        Order locBuy = order("LOC_BUY", null);
        when(orders.findByStrategyId(s.id(), TODAY, TODAY)).thenReturn(List.of(locBuy));
        when(calendar.findSession(TODAY)).thenReturn(Optional.empty());
        assertThat(CloseReportScope.inReportWindow(s, BEFORE_POST_CLOSE, batch, orders, calendar)).isTrue();
        when(calendar.findSession(TODAY)).thenThrow(new IllegalStateException("캘린더가 없습니다."));
        org.assertj.core.api.Assertions.assertThatThrownBy(() ->
                CloseReportScope.inReportWindow(s, BEFORE_POST_CLOSE, batch, orders, calendar))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void reportsWithoutOrders_activeStateAdvancingTypesOnly() {
        assertThat(CloseReportScope.reportsWithoutOrders(aStrategy().type(StrategyType.INFINITE).build())).isTrue();
        assertThat(CloseReportScope.reportsWithoutOrders(aStrategy().type(StrategyType.VR).build())).isTrue();
        assertThat(CloseReportScope.reportsWithoutOrders(aStrategy().type(StrategyType.PRIVACY).build())).isFalse();
        assertThat(CloseReportScope.reportsWithoutOrders(aStrategy().type(StrategyType.DCA).build())).isFalse();
        assertThat(CloseReportScope.reportsWithoutOrders(
                aStrategy().type(StrategyType.INFINITE).status(StrategyStatus.PAUSED).build())).isFalse();
    }

    // 주문 0건 리포트는 마감 배치가 남겨 둔 동안만 창을 막는다 — 휴장일(행 없음)·배치 종료 뒤 등록 전략은 추가·인출이 막히지 않아야 한다
    @Test
    void inReportWindow_withoutOrders_followsBatchPhase() {
        Strategy s = aStrategy().type(StrategyType.INFINITE).build();
        TradingBatchRunStore batch = mock(TradingBatchRunStore.class);
        OrderStore orders = mock(OrderStore.class);
        when(orders.findByStrategyId(s.id(), TODAY, TODAY)).thenReturn(List.of());

        when(batch.findPhase(TradingBatchJob.CLOSE, TODAY)).thenReturn(Optional.of(TradingBatchPhase.PLACED));
        assertThat(CloseReportScope.inReportWindow(s, AFTER_POST_CLOSE, batch, orders, regularCalendar())).isTrue();
        when(batch.findPhase(TradingBatchJob.CLOSE, TODAY)).thenReturn(Optional.of(TradingBatchPhase.PLACING)); // 접수 중단 — 리포트가 돌지 않는다
        assertThat(CloseReportScope.inReportWindow(s, AFTER_POST_CLOSE, batch, orders, regularCalendar())).isFalse();
        when(batch.findPhase(TradingBatchJob.CLOSE, TODAY)).thenReturn(Optional.of(TradingBatchPhase.DONE));
        assertThat(CloseReportScope.inReportWindow(s, AFTER_POST_CLOSE, batch, orders, regularCalendar())).isFalse();
        when(batch.findPhase(TradingBatchJob.CLOSE, TODAY)).thenReturn(Optional.empty());
        MarketCalendarPort holiday = mock(MarketCalendarPort.class);
        when(holiday.findSession(TODAY)).thenReturn(Optional.empty());
        assertThat(CloseReportScope.inReportWindow(s, AFTER_POST_CLOSE, batch, orders, holiday)).isFalse();
    }

    // 지난 거래일 리포트가 안 끝났으면 오늘 마감 전이라도 원장 변경을 막는다 — 그날 체결이 원장에 없다
    @Test
    void inReportWindow_unreportedPastDay_trueEvenBeforePostClose() {
        Strategy s = strategy(StrategyStatus.ACTIVE);
        TradingBatchRunStore batchRunStore = mock(TradingBatchRunStore.class);
        when(batchRunStore.hasUnreportedBefore(TODAY, s.id())).thenReturn(true);

        assertThat(CloseReportScope.inReportWindow(s, BEFORE_POST_CLOSE, batchRunStore, mock(OrderStore.class), mock(MarketCalendarPort.class))).isTrue();
    }
}
