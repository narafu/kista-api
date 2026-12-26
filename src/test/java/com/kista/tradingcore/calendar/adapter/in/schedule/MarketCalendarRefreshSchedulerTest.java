package com.kista.tradingcore.calendar.adapter.in.schedule;

import com.kista.shared.support.FixedClockTestConfig;
import com.kista.shared.platform.scheduling.SchedulerJobRunner;
import com.kista.shared.platform.scheduling.SchedulerLockService;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarRefreshPort;
import com.kista.tradingcore.calendar.adapter.out.persistence.MarketCalendarStore;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MarketCalendarRefreshSchedulerTest {

    @Test
    void onStartup_skipsYearsThatAlreadyHaveData() throws Exception {
        MarketCalendarRefreshPort refreshPort = mock(MarketCalendarRefreshPort.class);
        MarketCalendarStore calendarStore = mock(MarketCalendarStore.class);
        SchedulerJobRunner jobRunner = mock(SchedulerJobRunner.class);
        SchedulerLockService lockService = mock(SchedulerLockService.class);
        MarketCalendarRefreshScheduler scheduler =
                new MarketCalendarRefreshScheduler(refreshPort, calendarStore, jobRunner, lockService, FixedClockTestConfig.FIXED);

        int year = LocalDate.now(FixedClockTestConfig.FIXED).getYear();
        when(calendarStore.countByYear(year)).thenReturn(10L); // 당해 연도는 이미 적재됨
        when(calendarStore.hasCompleteSessionsForYear(year)).thenReturn(true);
        when(calendarStore.countByYear(year + 1)).thenReturn(0L);
        when(calendarStore.countByYear(year + 2)).thenReturn(0L);

        scheduler.onStartup();

        ArgumentCaptor<SchedulerLockService.LockedJob> lockCaptor = ArgumentCaptor.forClass(SchedulerLockService.LockedJob.class);
        verify(lockService).tryRunJob(eq("market-calendar-startup"), eq(Duration.ofHours(1)), lockCaptor.capture());
        lockCaptor.getValue().run();

        ArgumentCaptor<Runnable> jobCaptor = ArgumentCaptor.forClass(Runnable.class);
        verify(jobRunner).run(eq("기동 시 캘린더 초기 적재"), jobCaptor.capture());
        jobCaptor.getValue().run();

        verify(refreshPort, never()).refreshCalendar(year);
        verify(refreshPort).refreshCalendar(year + 1);
        verify(refreshPort).refreshCalendar(year + 2);
    }

    @Test
    void onStartup_skipsJobRunnerEntirelyWhenAllYearsPresent() throws Exception {
        MarketCalendarRefreshPort refreshPort = mock(MarketCalendarRefreshPort.class);
        MarketCalendarStore calendarStore = mock(MarketCalendarStore.class);
        SchedulerJobRunner jobRunner = mock(SchedulerJobRunner.class);
        SchedulerLockService lockService = mock(SchedulerLockService.class);
        MarketCalendarRefreshScheduler scheduler =
                new MarketCalendarRefreshScheduler(refreshPort, calendarStore, jobRunner, lockService, FixedClockTestConfig.FIXED);

        int year = LocalDate.now(FixedClockTestConfig.FIXED).getYear();
        when(calendarStore.countByYear(year)).thenReturn(10L);
        when(calendarStore.countByYear(year + 1)).thenReturn(5L);
        when(calendarStore.countByYear(year + 2)).thenReturn(1L);
        when(calendarStore.hasCompleteSessionsForYear(year)).thenReturn(true);
        when(calendarStore.hasCompleteSessionsForYear(year + 1)).thenReturn(true);
        when(calendarStore.hasCompleteSessionsForYear(year + 2)).thenReturn(true);

        scheduler.onStartup();

        ArgumentCaptor<SchedulerLockService.LockedJob> lockCaptor = ArgumentCaptor.forClass(SchedulerLockService.LockedJob.class);
        verify(lockService).tryRunJob(eq("market-calendar-startup"), eq(Duration.ofHours(1)), lockCaptor.capture());
        // 적재할 것이 없는 기동도 성공 — false면 락이 바로 풀려 완료가 기록되지 않는다
        assertThat(lockCaptor.getValue().run()).isTrue();

        // 3년치 모두 존재 — jobRunner 자체를 호출하지 않아 텔레그램 알림도 발생하지 않음
        verify(jobRunner, never()).run(org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(Runnable.class));
        verify(refreshPort, never()).refreshCalendar(org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void onStartup_backfillsHistoricalAndPartiallyLoadedYears() throws Exception {
        MarketCalendarRefreshPort refreshPort = mock(MarketCalendarRefreshPort.class);
        MarketCalendarStore calendarStore = mock(MarketCalendarStore.class);
        SchedulerJobRunner jobRunner = mock(SchedulerJobRunner.class);
        SchedulerLockService lockService = mock(SchedulerLockService.class);
        MarketCalendarRefreshScheduler scheduler =
                new MarketCalendarRefreshScheduler(refreshPort, calendarStore, jobRunner, lockService, FixedClockTestConfig.FIXED);
        int year = LocalDate.now(FixedClockTestConfig.FIXED).getYear();
        when(calendarStore.findYearsWithHolidays()).thenReturn(List.of(year - 1, year));
        when(calendarStore.countByYear(year - 1)).thenReturn(10L);
        when(calendarStore.countByYear(year)).thenReturn(10L);
        when(calendarStore.countByYear(year + 1)).thenReturn(10L);
        when(calendarStore.countByYear(year + 2)).thenReturn(10L);
        when(calendarStore.hasCompleteSessionsForYear(year + 1)).thenReturn(true);
        when(calendarStore.hasCompleteSessionsForYear(year + 2)).thenReturn(true);

        scheduler.onStartup();
        ArgumentCaptor<SchedulerLockService.LockedJob> lockCaptor = ArgumentCaptor.forClass(SchedulerLockService.LockedJob.class);
        verify(lockService).tryRunJob(eq("market-calendar-startup"), eq(Duration.ofHours(1)), lockCaptor.capture());
        lockCaptor.getValue().run();
        ArgumentCaptor<Runnable> jobCaptor = ArgumentCaptor.forClass(Runnable.class);
        verify(jobRunner).run(eq("기동 시 캘린더 초기 적재"), jobCaptor.capture());
        jobCaptor.getValue().run();

        verify(refreshPort).refreshCalendar(year - 1);
        verify(refreshPort).refreshCalendar(year);
        verify(refreshPort, never()).refreshCalendar(year + 1);
        verify(refreshPort, never()).refreshCalendar(year + 2);
    }

    @Test
    void onStartup_attemptsRemainingYearsAfterBackfillFailure() throws Exception {
        MarketCalendarRefreshPort refreshPort = mock(MarketCalendarRefreshPort.class);
        MarketCalendarStore calendarStore = mock(MarketCalendarStore.class);
        SchedulerJobRunner jobRunner = mock(SchedulerJobRunner.class);
        SchedulerLockService lockService = mock(SchedulerLockService.class);
        MarketCalendarRefreshScheduler scheduler =
                new MarketCalendarRefreshScheduler(refreshPort, calendarStore, jobRunner, lockService, FixedClockTestConfig.FIXED);
        int year = LocalDate.now(FixedClockTestConfig.FIXED).getYear();
        when(calendarStore.findYearsWithHolidays()).thenReturn(List.of(year - 1));
        doThrow(new IllegalStateException("provider failure")).when(refreshPort).refreshCalendar(year - 1);

        scheduler.onStartup();
        ArgumentCaptor<SchedulerLockService.LockedJob> lockCaptor = ArgumentCaptor.forClass(SchedulerLockService.LockedJob.class);
        verify(lockService).tryRunJob(eq("market-calendar-startup"), eq(Duration.ofHours(1)), lockCaptor.capture());
        lockCaptor.getValue().run();
        ArgumentCaptor<Runnable> jobCaptor = ArgumentCaptor.forClass(Runnable.class);
        verify(jobRunner).run(eq("기동 시 캘린더 초기 적재"), jobCaptor.capture());
        assertThatThrownBy(() -> jobCaptor.getValue().run()).isInstanceOf(IllegalStateException.class);
        verify(refreshPort).refreshCalendar(year);
        verify(refreshPort).refreshCalendar(year + 1);
        verify(refreshPort).refreshCalendar(year + 2);
    }

    @Test
    void refreshForNewYear_alwaysRefreshesRegardlessOfExistingData() throws Exception {
        MarketCalendarRefreshPort refreshPort = mock(MarketCalendarRefreshPort.class);
        MarketCalendarStore calendarStore = mock(MarketCalendarStore.class);
        SchedulerJobRunner jobRunner = mock(SchedulerJobRunner.class);
        SchedulerLockService lockService = mock(SchedulerLockService.class);
        MarketCalendarRefreshScheduler scheduler =
                new MarketCalendarRefreshScheduler(refreshPort, calendarStore, jobRunner, lockService, FixedClockTestConfig.FIXED);

        int year = LocalDate.now(FixedClockTestConfig.FIXED).getYear();

        scheduler.refreshForNewYear();

        ArgumentCaptor<SchedulerLockService.LockedJob> lockCaptor = ArgumentCaptor.forClass(SchedulerLockService.LockedJob.class);
        verify(lockService).tryRunJob(eq("market-calendar-yearly"), eq(Duration.ofHours(1)), lockCaptor.capture());
        lockCaptor.getValue().run();

        verify(jobRunner).run(eq("연간 캘린더 갱신 스케쥴러"), org.mockito.ArgumentMatchers.any(Runnable.class));
        // 연간 갱신 잡 내부 Runnable을 직접 실행해 존재 여부와 무관하게 3년치 모두 갱신되는지 검증
        ArgumentCaptor<Runnable> jobCaptor = ArgumentCaptor.forClass(Runnable.class);
        verify(jobRunner).run(eq("연간 캘린더 갱신 스케쥴러"), jobCaptor.capture());
        jobCaptor.getValue().run();

        verify(refreshPort).refreshCalendar(year);
        verify(refreshPort).refreshCalendar(year + 1);
        verify(refreshPort).refreshCalendar(year + 2);
        verify(calendarStore, never()).countByYear(org.mockito.ArgumentMatchers.anyInt());
    }

    @Test
    void daily_refreshesThisAndNextMonth_acrossYearEnd() throws Exception {
        // 월중에 공지된 임시 휴장·조기 마감을 다음 달 1일까지 기다리지 않게 매일 이번 달·다음 달을 다시 받는다
        MarketCalendarRefreshPort refreshPort = mock(MarketCalendarRefreshPort.class);
        SchedulerJobRunner jobRunner = mock(SchedulerJobRunner.class);
        SchedulerLockService lockService = mock(SchedulerLockService.class);
        Clock december = Clock.fixed(Instant.parse("2026-12-15T03:00:00Z"), TimeZones.KST);
        MarketCalendarRefreshScheduler scheduler =
                new MarketCalendarRefreshScheduler(refreshPort, mock(MarketCalendarStore.class), jobRunner, lockService, december);

        scheduler.refreshCurrentAndNextMonth();

        ArgumentCaptor<SchedulerLockService.LockedJob> lockCaptor = ArgumentCaptor.forClass(SchedulerLockService.LockedJob.class);
        verify(lockService).tryRunJob(eq("market-calendar-daily"), eq(Duration.ofMinutes(30)), lockCaptor.capture());
        lockCaptor.getValue().run();
        ArgumentCaptor<Runnable> jobCaptor = ArgumentCaptor.forClass(Runnable.class);
        verify(jobRunner).run(eq("일간 캘린더 갱신 스케쥴러"), jobCaptor.capture());
        jobCaptor.getValue().run();

        verify(refreshPort).refreshMonth(2026, 12);
        verify(refreshPort).refreshMonth(2027, 1);
    }

    @Test
    void daily_firstMonthFailure_stillRefreshesNextMonthAndReportsFailedMonth() throws Exception {
        MarketCalendarRefreshPort refreshPort = mock(MarketCalendarRefreshPort.class);
        SchedulerJobRunner jobRunner = mock(SchedulerJobRunner.class);
        SchedulerLockService lockService = mock(SchedulerLockService.class);
        Clock december = Clock.fixed(Instant.parse("2026-12-15T03:00:00Z"), TimeZones.KST);
        doThrow(new IllegalStateException("Alpaca 오류")).when(refreshPort).refreshMonth(2026, 12);

        new MarketCalendarRefreshScheduler(refreshPort, mock(MarketCalendarStore.class), jobRunner, lockService, december)
                .refreshCurrentAndNextMonth();
        ArgumentCaptor<SchedulerLockService.LockedJob> lockCaptor = ArgumentCaptor.forClass(SchedulerLockService.LockedJob.class);
        verify(lockService).tryRunJob(eq("market-calendar-daily"), eq(Duration.ofMinutes(30)), lockCaptor.capture());
        lockCaptor.getValue().run();
        ArgumentCaptor<Runnable> jobCaptor = ArgumentCaptor.forClass(Runnable.class);
        verify(jobRunner).run(eq("일간 캘린더 갱신 스케쥴러"), jobCaptor.capture());

        assertThatThrownBy(() -> jobCaptor.getValue().run())
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("2026-12").hasMessageContaining("Alpaca 오류").hasMessageNotContaining("2027-01");
        verify(refreshPort).refreshMonth(2027, 1);
    }
}
