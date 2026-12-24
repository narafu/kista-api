package com.kista.tradingcore.calendar.adapter.in.schedule;

import com.kista.shared.platform.scheduling.SchedulerJobRunner;
import com.kista.shared.platform.scheduling.SchedulerLockService;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.calendar.application.service.MarketCalendarRefreshService;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.YearMonth;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// 락 이름·점유 시간, 작업 이름, 갱신 대상 기간 — 적재 여부 판정과 부분 실패는 MarketCalendarRefreshServiceTest
class MarketCalendarRefreshSchedulerTest {

    private static final Clock DECEMBER = Clock.fixed(Instant.parse("2026-12-15T03:00:00Z"), TimeZones.KST);

    private final MarketCalendarRefreshService refreshService = mock(MarketCalendarRefreshService.class);
    private final SchedulerJobRunner jobRunner = mock(SchedulerJobRunner.class);
    private final SchedulerLockService lockService = mock(SchedulerLockService.class);
    private final MarketCalendarRefreshScheduler scheduler =
            new MarketCalendarRefreshScheduler(refreshService, jobRunner, lockService, DECEMBER);

    @Test
    void onStartup_refreshesMissingYears() throws Exception {
        scheduler.onStartup();
        lockedJob("market-calendar-startup", Duration.ofHours(1)).run();
        job("기동 시 캘린더 초기 적재").run();

        verify(refreshService).allYearsPresent(2026, 3);
        verify(refreshService).refreshMissingYears(2026, 3);
    }

    @Test
    void onStartup_skipsJobRunnerEntirelyWhenAllYearsPresent() throws Exception {
        when(refreshService.allYearsPresent(2026, 3)).thenReturn(true);

        scheduler.onStartup();

        // 적재할 것이 없는 기동도 성공 — false면 락이 바로 풀려 완료가 기록되지 않는다
        assertThat(lockedJob("market-calendar-startup", Duration.ofHours(1)).run()).isTrue();
        // jobRunner 자체를 호출하지 않아 텔레그램 알림도 발생하지 않음
        verify(jobRunner, never()).run(anyString(), any(Runnable.class));
    }

    @Test
    void refreshForNewYear_refreshesThreeYears() throws Exception {
        scheduler.refreshForNewYear();
        lockedJob("market-calendar-yearly", Duration.ofHours(1)).run();
        job("연간 캘린더 갱신 스케쥴러").run();

        verify(refreshService).refreshYears(2026, 3);
    }

    @Test
    void daily_refreshesThisAndNextMonth_acrossYearEnd() throws Exception {
        // 월중에 공지된 임시 휴장·조기 마감을 다음 달 1일까지 기다리지 않게 매일 이번 달·다음 달을 다시 받는다
        scheduler.refreshCurrentAndNextMonth();
        lockedJob("market-calendar-daily", Duration.ofMinutes(30)).run();
        job("일간 캘린더 갱신 스케쥴러").run();

        verify(refreshService).refreshMonths(List.of(YearMonth.of(2026, 12), YearMonth.of(2027, 1)));
    }

    private SchedulerLockService.LockedJob lockedJob(String lockName, Duration atMost) throws InterruptedException {
        ArgumentCaptor<SchedulerLockService.LockedJob> captor = ArgumentCaptor.forClass(SchedulerLockService.LockedJob.class);
        verify(lockService).tryRunJob(eq(lockName), eq(atMost), captor.capture());
        return captor.getValue();
    }

    private Runnable job(String jobName) {
        ArgumentCaptor<Runnable> captor = ArgumentCaptor.forClass(Runnable.class);
        verify(jobRunner).run(eq(jobName), captor.capture());
        return captor.getValue();
    }
}
