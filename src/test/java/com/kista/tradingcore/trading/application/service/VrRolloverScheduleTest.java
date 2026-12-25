package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.matching.domain.model.StrategyVrDetail;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("VrRolloverSchedule — 다음 롤오버 일정")
class VrRolloverScheduleTest {

    @Test
    @DisplayName("정지 중 주기를 줄였으면 첫 구간은 옛 주기, 그다음은 새 주기로 이어 센다 — 재개 뒤 한 번만 롤오버한다")
    void shortenedIntervalWhilePaused_rollsOnce() {
        LocalDate start = LocalDate.of(2026, 6, 2);
        LocalDate today = LocalDate.of(2026, 9, 15);
        MarketCalendarPort calendar = calendar(Set.of());

        VrRolloverSchedule schedule = VrRolloverSchedule.next(interval(4), interval(1), start, today, calendar);

        assertThat(schedule.rolloverDate()).isEqualTo(today); // 6-02 + 4주 + 1주 × 11
        assertThat(schedule.weeks()).isEqualTo(15);
        assertThat(nextAfter(schedule, interval(1), today, calendar)).isAfter(today);
    }

    @Test
    @DisplayName("휴장으로 앞당겨진 롤오버일 뒤에는 그 날짜부터 다음 주기를 센다 — 정지하지 않았을 때와 같은 날짜")
    void afterEarlyRollover_countsFromRolloverDate() {
        LocalDate today = LocalDate.of(2027, 1, 30);
        MarketCalendarPort calendar = calendar(Set.of(LocalDate.of(2027, 1, 19))); // KST 1-19(화) = 미국 MLK 휴장

        VrRolloverSchedule schedule = VrRolloverSchedule.next(interval(2), interval(2), LocalDate.of(2027, 1, 5), today, calendar);

        assertThat(schedule.rolloverDate()).isEqualTo(today); // 1-05 → 1-16(당김) → 1-30
        assertThat(schedule.weeks()).isEqualTo(4);
    }

    @Test
    @DisplayName("언제 재개해도 롤오버 직후의 다음 롤오버일은 오늘보다 뒤이고, 날짜·주수는 쉬지 않고 돌렸을 때와 같다")
    void anyResumeDate_matchesUninterruptedSchedule() {
        MarketCalendarPort calendar = calendar(Set.of(LocalDate.of(2027, 1, 19), LocalDate.of(2027, 2, 16), LocalDate.of(2027, 3, 27)));
        LocalDate start = LocalDate.of(2027, 1, 5);
        LocalDate lastRolled = start;
        long weeks = 0;
        for (LocalDate today = start; today.isBefore(start.plusWeeks(20)); today = today.plusDays(1)) {
            VrRolloverSchedule daily = VrRolloverSchedule.next(interval(2), interval(2), lastRolled, today, calendar);
            if (!today.isBefore(daily.rolloverDate())) { // 매일 돌린 전략의 롤오버
                lastRolled = daily.rolloverDate();
                weeks += daily.weeks();
            }
            if (lastRolled.equals(start)) continue;
            VrRolloverSchedule resumed = VrRolloverSchedule.next(interval(2), interval(2), start, today, calendar);
            assertThat(resumed.rolloverDate()).as("재개일 %s", today).isEqualTo(lastRolled);
            assertThat(resumed.weeks()).isEqualTo(weeks);
            assertThat(nextAfter(resumed, interval(2), today, calendar)).isAfter(today);
        }
    }

    @Test
    @DisplayName("시작일이 없으면 null, 시작 전이면 첫 롤오버일")
    void noStartOrFutureStart() {
        MarketCalendarPort calendar = calendar(Set.of());
        LocalDate start = LocalDate.of(2026, 6, 2);
        assertThat(VrRolloverSchedule.next(interval(4), interval(4), null, start, calendar)).isNull();
        assertThat(VrRolloverSchedule.next(interval(4), interval(4), start, start.minusDays(3), calendar).rolloverDate()).isEqualTo(start.plusWeeks(4));
    }

    // 롤오버로 열린 새 사이클의 다음 롤오버일
    private static LocalDate nextAfter(VrRolloverSchedule rolled, StrategyVrDetail active, LocalDate today, MarketCalendarPort calendar) {
        return VrRolloverSchedule.next(active, active, rolled.rolloverDate(), today, calendar).rolloverDate();
    }

    // KST 일·월과 지정 휴장일만 닫힌 캘린더
    private static MarketCalendarPort calendar(Set<LocalDate> holidays) {
        MarketCalendarPort calendar = mock(MarketCalendarPort.class);
        when(calendar.isMarketOpen(any())).thenAnswer(inv -> {
            LocalDate date = inv.getArgument(0);
            return date.getDayOfWeek() != DayOfWeek.SUNDAY && date.getDayOfWeek() != DayOfWeek.MONDAY && !holidays.contains(date);
        });
        return calendar;
    }

    private static StrategyVrDetail interval(int weeks) {
        return new StrategyVrDetail(UUID.randomUUID(), weeks, new BigDecimal("15.00"), 0,
                10, 52, 26, 10, new BigDecimal("0.50"), 52, 26, new BigDecimal("0.50"));
    }
}
