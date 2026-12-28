package com.kista.tradingcore.trading.application.service;

import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.domain.model.MarketSessionTimes;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;

import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class VrCycleStartTest {

    private static Instant kst(int month, int day, int hour, int minute) {
        return LocalDateTime.of(2026, month, day, hour, minute).atZone(TimeZones.KST).toInstant();
    }

    private static final Function<Instant, LocalDate> NO_LOOKUP = at -> {
        throw new AssertionError("거래일을 조회하지 않아야 한다: " + at);
    };

    // 금 12-25 시작 → 12-26(미국 금 성탄 휴장)·주말을 지나 첫 매매 거래일 12-29, 개장 배치는 월 12-28 23:30 KST
    private MarketCalendarPort christmasCalendar() {
        MarketCalendarPort calendar = mock(MarketCalendarPort.class);
        when(calendar.findSession(any())).thenReturn(Optional.empty());
        when(calendar.findSession(LocalDate.of(2026, 12, 29))).thenReturn(Optional.of(new MarketSessionTimes(
                Instant.parse("2026-12-28T14:30:00Z"), Instant.parse("2026-12-28T21:00:00Z"))));
        return calendar;
    }

    @Test
    void firstCycle_startsAtFirstTradingSessionOpen_overWeekendAndHoliday() {
        StrategyCycle cycle = aStrategyCycle().startDate(LocalDate.of(2026, 12, 25)).build();
        Predicate<Instant> started = VrCycleStart.startedAt(cycle, () -> Optional.of(cycle), christmasCalendar(), NO_LOOKUP);

        assertThat(started.test(kst(12, 25, 20, 0))).isFalse(); // 시작일 저녁
        assertThat(started.test(kst(12, 26, 10, 0))).isFalse(); // 토 — 옛 규칙은 시작 후
        assertThat(started.test(kst(12, 28, 23, 29))).isFalse(); // 첫 개장 직전
        assertThat(started.test(kst(12, 28, 23, 30))).isTrue();  // 첫 개장 배치 시각
        assertThat(started.test(kst(12, 29, 10, 0))).isTrue();
    }

    @Test
    void firstCycle_readsCalendarOnceAndOnlyWhenAsked() {
        StrategyCycle cycle = aStrategyCycle().startDate(LocalDate.of(2026, 12, 25)).build();
        MarketCalendarPort calendar = christmasCalendar();
        Predicate<Instant> started = VrCycleStart.startedAt(cycle, () -> Optional.of(cycle), calendar, NO_LOOKUP);
        verify(calendar, never()).findSession(any()); // 조정이 없으면 읽지 않는다

        started.test(kst(12, 26, 10, 0));
        started.test(kst(12, 29, 10, 0));

        verify(calendar, org.mockito.Mockito.times(1)).findSession(LocalDate.of(2026, 12, 29));
    }

    @Test
    void firstCycle_calendarMissing_fallsBackToTradeDateRule() {
        StrategyCycle cycle = aStrategyCycle().startDate(LocalDate.of(2026, 12, 25)).build();
        MarketCalendarPort calendar = mock(MarketCalendarPort.class);
        when(calendar.findSession(any())).thenThrow(new IllegalStateException("시장 세션 미적재")); // 미적재 계약(MarketCalendarStore.findSession)
        Predicate<Instant> started = VrCycleStart.startedAt(cycle, () -> Optional.of(cycle), calendar, NO_LOOKUP);

        assertThat(started.test(kst(12, 24, 23, 0))).isFalse();
        assertThat(started.test(kst(12, 26, 10, 0))).isTrue();
    }

    @Test
    void rolledCycle_daysOtherThanStartAreClassifiedWithoutTradeDateLookup() {
        // 롤오버 사이클은 기존 규칙 — 거래일은 조정 시각의 KST 날짜이거나 다음 날이라, 시작일과 다른 날은 세션을 읽지 않고 판정된다
        LocalDate start = LocalDate.of(2026, 12, 14);
        StrategyCycle cycle = aStrategyCycle().startDate(start).build();
        Predicate<Instant> started = VrCycleStart.startedAt(cycle, Optional::empty, mock(MarketCalendarPort.class), NO_LOOKUP);

        assertThat(started.test(start.minusDays(1).atTime(23, 0).atZone(TimeZones.KST).toInstant())).isFalse();
        assertThat(started.test(start.plusDays(1).atTime(1, 0).atZone(TimeZones.KST).toInstant())).isTrue();
    }

    @Test
    void rolledCycle_startDayUsesTradeDateOfTheTime() {
        // 시작일 당일만 그 시각의 거래일로 본다 — 마감 경계 전이면 거래일 = 시작일(시작 전), 뒤면 다음 날(시작 후)
        LocalDate start = LocalDate.of(2026, 12, 14);
        StrategyCycle cycle = aStrategyCycle().startDate(start).build();
        List<Instant> lookedUp = new ArrayList<>();
        Function<Instant, LocalDate> tradeDateAt = at -> {
            lookedUp.add(at);
            return at.atZone(TimeZones.KST).getHour() < 5 ? start : start.plusDays(1);
        };
        Predicate<Instant> started = VrCycleStart.startedAt(cycle, Optional::empty, mock(MarketCalendarPort.class), tradeDateAt);

        assertThat(started.test(start.atTime(3, 0).atZone(TimeZones.KST).toInstant())).isFalse();
        assertThat(started.test(start.atTime(12, 0).atZone(TimeZones.KST).toInstant())).isTrue();
        assertThat(lookedUp).hasSize(2);
    }
}
