package com.kista.tradingcore.calendar.application.service;

import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.domain.model.MarketSessionTimes;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SessionTradeDatesTest {

    private final MarketCalendarPort calendar = mock(MarketCalendarPort.class);

    @Test
    void actualCloseDeterminesBoundaryForEarlyDstAndStandardSessions() {
        checkBoundary(LocalDate.of(2026, 11, 28), 3, 0);
        checkBoundary(LocalDate.of(2026, 6, 3), 5, 0);
        checkBoundary(LocalDate.of(2026, 1, 6), 6, 0);
    }

    private void checkBoundary(LocalDate date, int hour, int minute) {
        ZonedDateTime close = date.atTime(hour, minute).atZone(TimeZones.KST);
        when(calendar.findSession(date)).thenReturn(Optional.of(new MarketSessionTimes(close.minusHours(6).toInstant(), close.toInstant())));
        ZonedDateTime boundary = close.minusMinutes(30);
        assertThat(SessionTradeDates.nextTradeDate(boundary.minusNanos(1), calendar)).isEqualTo(date);
        assertThat(SessionTradeDates.nextTradeDate(boundary, calendar)).isEqualTo(date.plusDays(1));
    }

    @Test
    void holidayUsesExistingBoundaryButMissingCalendarFailsClosedForNextTradeDate() {
        LocalDate date = LocalDate.of(2026, 1, 6);
        ZonedDateTime time = date.atTime(4, 30).atZone(TimeZones.KST);
        when(calendar.findSession(date)).thenReturn(Optional.empty());
        assertThat(SessionTradeDates.nextTradeDate(time, calendar)).isEqualTo(date.plusDays(1));
        when(calendar.findSession(date)).thenThrow(new IllegalStateException("캘린더가 없습니다."));
        assertThatThrownBy(() -> SessionTradeDates.nextTradeDate(time, calendar)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void tradeDateResolverReadsEachDateOnceAndUsesActualClose() {
        // 이미 일어난 시각을 여러 번 분류할 때 날짜별 세션은 한 번만 읽는다 — 경계는 nextTradeDate와 같다(실제 마감 30분 전)
        LocalDate date = LocalDate.of(2026, 1, 6);
        ZonedDateTime close = date.atTime(6, 0).atZone(TimeZones.KST);
        when(calendar.findSession(date)).thenReturn(Optional.of(new MarketSessionTimes(close.minusHours(6).toInstant(), close.toInstant())));
        Function<Instant, LocalDate> resolver = SessionTradeDates.tradeDateResolver(calendar);

        assertThat(resolver.apply(close.minusMinutes(31).toInstant())).isEqualTo(date);
        assertThat(resolver.apply(close.minusMinutes(30).toInstant())).isEqualTo(date.plusDays(1));
        verify(calendar, times(1)).findSession(date);
    }

    @Test
    void tradeDateResolverFallsBackToHolidayBoundaryWhenSessionIsMissingOrInvalid() {
        // 지난 시각 분류(개장 pool 등)는 세션 행이 없거나 깨져도 막지 않고 휴장일과 같은 04:30 KST 경계로 본다
        LocalDate missing = LocalDate.of(2027, 1, 4);
        LocalDate invalid = LocalDate.of(2027, 1, 5);
        when(calendar.findSession(missing)).thenThrow(new IllegalStateException("시장 세션 미적재: " + missing));
        when(calendar.findSession(invalid)).thenThrow(new IllegalStateException("잘못된 시장 세션: " + invalid));
        Function<Instant, LocalDate> resolver = SessionTradeDates.tradeDateResolver(calendar);

        for (LocalDate date : List.of(missing, invalid)) {
            assertThat(resolver.apply(date.atTime(4, 29).atZone(TimeZones.KST).toInstant())).isEqualTo(date);
            assertThat(resolver.apply(date.atTime(4, 30).atZone(TimeZones.KST).toInstant())).isEqualTo(date.plusDays(1));
            verify(calendar, times(1)).findSession(date);
        }
    }

    @Test
    void cancelCandidatesAreTodayAndTomorrowKstWithoutCalendar() {
        // 캘린더 조회 없이(미적재여도) 경계 전·후 모두 오늘·내일을 반환한다 — 다음 거래일은 항상 이 둘 중 하나
        LocalDate date = LocalDate.of(2026, 11, 28);
        for (int hour : new int[]{0, 2, 4, 6, 23}) {
            ZonedDateTime now = date.atTime(hour, 0).atZone(TimeZones.KST);
            assertThat(SessionTradeDates.tradeDateCandidates(now)).isEqualTo(List.of(date, date.plusDays(1)));
        }
        // 다른 시간대 입력도 KST 날짜로 판단한다(UTC 20:00 = KST 다음날 05:00)
        assertThat(SessionTradeDates.tradeDateCandidates(date.atTime(20, 0).atZone(ZoneId.of("UTC"))))
                .isEqualTo(List.of(date.plusDays(1), date.plusDays(2)));
        verifyNoInteractions(calendar);
    }

    @Test
    void previousUsSessionSkipsWeekendAndHolidayAndExcludesGivenDay() {
        // 12-28(월) 직전 개장일은 12-25(금, 휴장)·주말을 건너뛴 12-24(목) — 당일이 개장일이어도 당일은 아니다
        LocalDate thursday = LocalDate.of(2026, 12, 24);
        LocalDate monday = LocalDate.of(2026, 12, 28);
        when(calendar.isUsSessionOpen(monday)).thenReturn(true);
        when(calendar.isUsSessionOpen(thursday)).thenReturn(true);
        assertThat(SessionTradeDates.previousUsSession(monday, calendar)).contains(thursday);
        // 탐색 상한 안에 개장일이 없으면 empty
        assertThat(SessionTradeDates.previousUsSession(LocalDate.of(2026, 6, 1), calendar)).isEmpty();
    }

    @Test
    void lastOpenOnOrBeforeReturnsSameDayWhenOpen() {
        // 당일이 거래일이면 당일
        LocalDate date = LocalDate.of(2026, 12, 23);
        when(calendar.isMarketOpen(date)).thenReturn(true);
        assertThat(SessionTradeDates.lastOpenOnOrBefore(date, calendar)).contains(date);
    }

    @Test
    void lastOpenOnOrBeforePullsBackOverWeekendAndHoliday() {
        // 비거래일이면 직전 거래일 — 12-26(토)·12-25(금, 휴장) → 12-24(목)
        LocalDate thursday = LocalDate.of(2026, 12, 24);
        when(calendar.isMarketOpen(thursday)).thenReturn(true);
        assertThat(SessionTradeDates.lastOpenOnOrBefore(LocalDate.of(2026, 12, 26), calendar)).contains(thursday);
    }

    @Test
    void lastOpenOnOrBeforeIsEmptyWhenNothingOpensInRange() {
        // 범위 안에 개장일이 없으면 empty — 호출부가 원래 날짜로 폴백
        assertThat(SessionTradeDates.lastOpenOnOrBefore(LocalDate.of(2026, 12, 23), calendar)).isEmpty();
    }

    @Test
    void lastOpenOnOrBeforeStopsAtUnloadedYearInsteadOfPullingIntoPreviousYear() {
        // 연초 due일의 연도 캘린더가 미적재면 직전 연도 말 거래일로 당기지 않고 empty
        LocalDate due = LocalDate.of(2028, 1, 4);
        LocalDate lastYearOpen = LocalDate.of(2027, 12, 31);
        when(calendar.isCalendarMissing(due)).thenReturn(true);
        when(calendar.isMarketOpen(lastYearOpen)).thenReturn(true);
        assertThat(SessionTradeDates.lastOpenOnOrBefore(due, calendar)).isEmpty();
    }
}
