package com.kista.tradingcore.trading.adapter.in.schedule;

import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.domain.model.MarketSessionTimes;
import com.kista.tradingcore.trading.application.port.output.TradingBatchRunPort;
import com.kista.tradingcore.trading.application.port.output.TradingErrorReportPort;
import com.kista.tradingcore.trading.domain.model.TradingBatchJob;
import com.kista.tradingcore.trading.domain.model.TradingBatchPhase;
import com.kista.tradingcore.trading.domain.model.TradingBatchStep;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.LocalDate;
import java.time.Clock;
import java.time.Instant;
import java.time.DayOfWeek;
import java.time.ZonedDateTime;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.*;

// 재개 판정 표(spec 6장) — 2026-10은 미국 DST: 장마감 05:00 KST, 마감 접수 마감 04:50. 10-05가 월요일
@ExtendWith(MockitoExtension.class)
class TradingBatchResumerTest {

    @Mock TradingBatchRunPort batchRunPort;
    @Mock TradingCloseScheduler closeScheduler;
    @Mock TradingOpenScheduler openScheduler;
    @Mock TradingErrorReportPort errorReportPort;
    @Mock MarketCalendarPort calendar;
    @Mock Clock clock;

    Instant now;

    TradingBatchResumer resumer;

    private static final LocalDate TUE = LocalDate.of(2026, 10, 6);
    private static final LocalDate WED = LocalDate.of(2026, 10, 7);

    @BeforeEach
    void setUp() {
        resumer = new TradingBatchResumer(batchRunPort, closeScheduler, openScheduler, errorReportPort, clock, calendar);
        lenient().when(clock.withZone(TimeZones.KST)).thenReturn(clock);
        lenient().when(clock.getZone()).thenReturn(TimeZones.KST);
        lenient().when(clock.instant()).thenAnswer(_ -> now);
        lenient().when(calendar.findSession(any())).thenAnswer(invocation -> {
            LocalDate date = invocation.getArgument(0);
            if (date.getDayOfWeek() == DayOfWeek.MONDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY) return Optional.empty();
            return Optional.of(new MarketSessionTimes(date.minusDays(1).atTime(22, 30).atZone(TimeZones.KST).toInstant(),
                    date.atTime(5, 0).atZone(TimeZones.KST).toInstant()));
        });
    }

    private static ZonedDateTime kst(int month, int day, int hour, int minute) {
        return ZonedDateTime.of(2026, month, day, hour, minute, 0, 0, TimeZones.KST);
    }

    private void phase(TradingBatchJob job, LocalDate date, TradingBatchPhase phase) {
        // 개장 재개 전에 마감 예약 복구가 다른 job·날짜로 조회하므로 lenient
        lenient().when(batchRunPort.findPhase(job, date)).thenReturn(Optional.ofNullable(phase));
    }

    private void resume(ZonedDateTime time) {
        now = time.toInstant();
        resumer.resume(time);
    }

    @Test
    void close_noRow_beforeCutoff_resumesFullBatch() throws Exception {
        phase(TradingBatchJob.CLOSE, WED, null);

        resume(kst(10, 7, 4, 40));

        verify(closeScheduler).resume();
        verify(closeScheduler, never()).resumeReport();
    }

    @Test
    void close_planned_afterCutoff_alertsAndReportsOnly() throws Exception {
        phase(TradingBatchJob.CLOSE, WED, TradingBatchPhase.PLANNED);

        resume(kst(10, 7, 4, 55));

        verify(closeScheduler, never()).resume();
        verify(closeScheduler).resumeReport(); // 이미 접수된 주문의 체결은 원장에 반영한다
        verify(errorReportPort).reportError(argThat(e -> e.getMessage().contains("재개 불가")));
    }

    @Test
    void close_placing_beforeCutoff_warnsThenResumes() throws Exception {
        phase(TradingBatchJob.CLOSE, WED, TradingBatchPhase.PLACING);

        resume(kst(10, 7, 4, 40));

        verify(errorReportPort).reportError(argThat(e -> e.getMessage().contains("이중 접수")));
        verify(closeScheduler).resume();
    }

    @Test
    void close_placed_anyTimeInWindow_resumesReport() throws Exception {
        phase(TradingBatchJob.CLOSE, WED, TradingBatchPhase.PLACED);

        resume(kst(10, 7, 10, 0));

        verify(closeScheduler).reserveReportIfPending(WED); // false(mock 기본값) → 기존 알림 + 재개
        verify(errorReportPort).reportError(argThat(e -> e.getMessage().contains("리포트 재개")));
        verify(closeScheduler).resumeReport();
        verify(closeScheduler, never()).resume();
    }

    @Test
    void close_placed_reportReservable_reservesWithoutAlertOrResume() throws Exception {
        phase(TradingBatchJob.CLOSE, WED, TradingBatchPhase.PLACED);
        when(closeScheduler.reserveReportIfPending(WED)).thenReturn(true);

        resume(kst(10, 7, 4, 40));

        verify(closeScheduler, never()).resumeReport();
        verifyNoInteractions(errorReportPort);
    }

    @Test
    void close_done_nothing() throws Exception {
        phase(TradingBatchJob.CLOSE, WED, TradingBatchPhase.DONE);

        resume(kst(10, 7, 4, 40));

        verify(closeScheduler, never()).resume();
        verify(closeScheduler, never()).resumeReport();
        verify(openScheduler, never()).resume(any());
        verifyNoInteractions(errorReportPort);
    }

    @Test
    void monday_morning_reservesOnlyWithoutResuming() throws Exception {
        resume(kst(10, 5, 5, 0)); // 월요일 — 당일 마감 배치 없음, 화요일 마감·개장은 예약만

        verify(closeScheduler).schedule(TUE);
        verify(openScheduler).register(LocalDate.of(2026, 10, 5));
        verify(openScheduler).register(TUE);
        verify(closeScheduler, never()).resume();
        verify(openScheduler, never()).resume(any());
        verifyNoInteractions(errorReportPort);
    }

    // 개장 단계 판정은 TradingOpenScheduler#register(판정표 OPEN_PLACE)가 한다 — 재개기는 Run일 때만 알림·재실행

    @Test
    void open_registersTodayAndTomorrow() {
        resume(kst(10, 5, 21, 59)); // 개장 전 기동 — 예약만 걸고 알림 없음

        verify(openScheduler).register(LocalDate.of(2026, 10, 5));
        verify(openScheduler).register(TUE);
        verifyNoInteractions(errorReportPort);
    }

    @Test
    void open_run_alertsAndResumesWithTradeDate() throws Exception {
        phase(TradingBatchJob.OPEN, TUE, null);
        when(openScheduler.register(TUE)).thenReturn(new TradingBatchStep.Decision.Run(false));

        resume(kst(10, 5, 23, 0));

        verify(errorReportPort).reportError(argThat(e -> e.getMessage().equals("[재개] trading-open 개장 배치 재실행 (phase=null, 거래일 2026-10-06)")));
        verify(openScheduler).resume(TUE);
    }

    @Test
    void open_runAfterMidnight_tradeDateIsToday() throws Exception {
        phase(TradingBatchJob.OPEN, TUE, TradingBatchPhase.STARTED);
        when(openScheduler.register(TUE)).thenReturn(new TradingBatchStep.Decision.Run(false));

        resume(kst(10, 6, 0, 30)); // 화 00:30 — 거래일 화

        verify(openScheduler).resume(TUE);
        verify(openScheduler, never()).resume(WED);
    }

    @Test
    void open_runInterruptedWhilePlacing_warnsThenResumes() throws Exception {
        phase(TradingBatchJob.OPEN, TUE, TradingBatchPhase.PLACING);
        when(openScheduler.register(TUE)).thenReturn(new TradingBatchStep.Decision.Run(true));

        resume(kst(10, 5, 23, 0));

        verify(errorReportPort).reportError(argThat(e -> e.getMessage().contains("[재개 경고] trading-open 접수 도중 중단")));
        verify(openScheduler).resume(TUE);
    }

    @Test
    void open_reserveSkipOrMissed_noAlertNoResume() throws Exception {
        when(openScheduler.register(LocalDate.of(2026, 10, 5))).thenReturn(new TradingBatchStep.Decision.Missed("[개장 재개 누락] 거래일 또는 시각 경과 — 2026-10-05", false));
        when(openScheduler.register(TUE)).thenReturn(new TradingBatchStep.Decision.Reserve(Instant.parse("2026-10-05T13:30:00Z")));

        resume(kst(10, 5, 22, 10));

        verify(openScheduler, never()).resume(any());
        verifyNoInteractions(errorReportPort); // 기동 재개의 창 경과는 옛 재개기처럼 조용히 넘긴다
    }

    @Test
    void close_resumeThrows_reportedToAdmin() throws Exception {
        phase(TradingBatchJob.CLOSE, WED, null);
        doThrow(new IllegalStateException("boom")).when(closeScheduler).resume();

        resume(kst(10, 7, 4, 40));

        verify(errorReportPort).reportError(argThat(e -> e.getMessage().contains("boom")));
    }

    @Test
    void close_started_beforeCutoff_resumesFullBatch() throws Exception {
        phase(TradingBatchJob.CLOSE, WED, TradingBatchPhase.STARTED); // 수동 DONE을 덮어쓴 cron 시작 기록

        resume(kst(10, 7, 4, 40));

        verify(closeScheduler).resume();
    }

    @Test
    void beforeOrderTime_reservesCloseAndResumesOpen() throws Exception {
        when(openScheduler.register(WED)).thenReturn(new TradingBatchStep.Decision.Run(false));

        resume(kst(10, 7, 0, 30));

        verify(closeScheduler).schedule(WED);
        verify(closeScheduler, never()).resume();
        verify(openScheduler).resume(WED);
    }

    @Test
    void earlyClose_afterOrderTimePrioritizesCloseAndSkipsOpen() throws Exception {
        ZonedDateTime time = kst(10, 7, 1, 35);
        when(calendar.findSession(WED)).thenReturn(Optional.of(new MarketSessionTimes(
                kst(10, 6, 22, 30).toInstant(), kst(10, 7, 2, 0).toInstant())));

        resume(time);

        verify(closeScheduler).resume();
        verify(openScheduler, never()).resume(any()); // 조기 마감 접수 창이면 개장 판정은 Missed(register 목 기본값은 null)
    }

    @Test
    void holiday_skipsReservationAndRecovery() throws Exception {
        when(calendar.findSession(WED)).thenReturn(Optional.empty());

        resume(kst(10, 7, 0, 30));

        verify(closeScheduler, never()).schedule(WED);
        verify(closeScheduler, never()).resume();
        verify(openScheduler, never()).resume(any());
        verifyNoInteractions(errorReportPort);
    }

    @Test
    void missingSession_reportsErrorAndContinuesOtherSteps() throws Exception {
        when(calendar.findSession(WED)).thenThrow(new IllegalStateException("not loaded"));

        resume(kst(10, 7, 0, 30));

        verify(errorReportPort).reportError(argThat(e -> e.getMessage().contains("not loaded"))); // 단계별 격리 — 다른 거래일 예약·개장 판정은 계속
        verify(closeScheduler, never()).resume();
        verify(openScheduler).register(WED);
        verify(openScheduler, never()).resume(any());
    }
}
