package com.kista.tradingcore.calendar.adapter.out.persistence;

import com.kista.shared.support.DataJpaTestBase;
import com.kista.tradingcore.calendar.domain.model.MarketCalendarTradingDay;
import com.kista.tradingcore.calendar.domain.model.MarketSessionTimes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@Import(MarketCalendarStore.class)
@Execution(ExecutionMode.SAME_THREAD) // @DataJpaTest + parallel execution — 트랜잭션 경합 방지
class MarketCalendarStoreTest extends DataJpaTestBase {

    @Autowired MarketCalendarStore calendarStore;
    @Autowired UsMarketSessionJpaRepository sessionRepository;
    @Autowired UsMarketHolidayJpaRepository holidayRepository;

    @Test
    void findHolidaysForMonth_returnsOnlyHolidaysWithinMonthBoundaryInDateOrder() {
        // 7월 경계: 6월 마지막날·8월 첫 평일 휴장은 제외되어야 함
        loadMonth(2026, 6, LocalDate.of(2026, 6, 30));
        loadMonth(2026, 8, LocalDate.of(2026, 8, 3));
        // 늦은 날짜를 먼저 저장한다 — 조회가 ORDER BY 없이 저장 순서로 나오면 날짜순 단언이 깨진다
        holidayRepository.saveAll(List.of(UsMarketHolidayEntity.of(LocalDate.of(2026, 7, 24)),
                UsMarketHolidayEntity.of(LocalDate.of(2026, 7, 3))));

        List<LocalDate> found = calendarStore.findHolidaysForMonth(2026, 7);

        assertThat(found).containsExactlyElementsOf(List.of(LocalDate.of(2026, 7, 3), LocalDate.of(2026, 7, 24)));
    }

    @Test
    void replaceSessionsByMonth_calledTwice_replacesRatherThanAccumulates() {
        loadMonth(2026, 7, LocalDate.of(2026, 7, 3), LocalDate.of(2026, 7, 24));

        // 같은 달을 다른 목록으로 재적재 — 기존 행은 삭제되고 새 목록으로 교체되어야 함
        loadMonth(2026, 7, LocalDate.of(2026, 7, 10));

        List<LocalDate> found = calendarStore.findHolidaysForMonth(2026, 7);

        assertThat(found).containsExactly(LocalDate.of(2026, 7, 10));
    }

    @Test
    void replaceSessionsByYear_calledTwice_replacesRatherThanAccumulates() {
        loadYear(2026, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 25));

        loadYear(2026, LocalDate.of(2026, 7, 3));

        assertThat(calendarStore.countByYear(2026)).isEqualTo(1);
        assertThat(calendarStore.findHolidaysForMonth(2026, 7)).containsExactly(LocalDate.of(2026, 7, 3));
        assertThat(calendarStore.findHolidaysForMonth(2026, 1)).isEmpty();
    }

    @Test
    void isMarketOpen_holidayUtcDate_returnsFalse() {
        // isMarketOpen(date)는 KST 도메인 날짜를 -1일 하여 UTC(=US 거래일) 기준으로 조회
        // KST 2026-07-04 → UTC 2026-07-03 을 휴장일로 등록
        loadYear(2026, LocalDate.of(2026, 7, 3));

        assertThat(calendarStore.isMarketOpen(LocalDate.of(2026, 7, 4))).isFalse();
    }

    @Test
    void isMarketOpen_weekday_notHoliday_returnsTrue() {
        // 2026-07-01(수, KST) → UTC 2026-06-30(화), 평일이며 휴장일 아님
        loadYear(2026, LocalDate.of(2026, 7, 3));

        assertThat(calendarStore.isMarketOpen(LocalDate.of(2026, 7, 1))).isTrue();
    }

    @Test
    void isMarketOpen_weekend_returnsFalse() {
        // 2026-07-05(일, KST) → UTC 2026-07-04(토) — 주말은 캘린더 데이터 유무와 무관하게 폐장
        loadYear(2026, LocalDate.of(2026, 7, 3));

        assertThat(calendarStore.isMarketOpen(LocalDate.of(2026, 7, 5))).isFalse();
    }

    @Test
    void isMarketOpen_noCalendarDataForYear_fallsBackToClosed() {
        // 해당 연도 데이터가 전혀 없으면 안전 폴백으로 폐장 처리
        assertThat(calendarStore.isMarketOpen(LocalDate.of(2099, 7, 1))).isFalse();
    }

    @Test
    void findSession_usesNewYorkDstAndActualEarlyClose() {
        calendarStore.replaceSessionsByMonth(2026, 3, List.of(
                day("2026-03-06", "09:30", "16:00"),
                day("2026-03-09", "09:30", "16:00")));
        calendarStore.replaceSessionsByMonth(2026, 11, List.of(
                day("2026-11-27", "09:30", "13:00")));

        assertThat(calendarStore.findSession(LocalDate.parse("2026-03-07"))).contains(
                times("2026-03-06T14:30:00Z", "2026-03-06T21:00:00Z"));
        assertThat(calendarStore.findSession(LocalDate.parse("2026-03-10"))).contains(
                times("2026-03-09T13:30:00Z", "2026-03-09T20:00:00Z"));
        assertThat(calendarStore.findSession(LocalDate.parse("2026-11-28"))).contains(
                times("2026-11-27T14:30:00Z", "2026-11-27T18:00:00Z"));
        assertThat(calendarStore.findSession(LocalDate.parse("2026-11-27"))).isEmpty();
        assertThat(calendarStore.findSession(LocalDate.parse("2026-11-29"))).isEmpty();
        assertThatThrownBy(() -> calendarStore.findSession(LocalDate.parse("2026-12-02"))) // 미국 12-01 = 12월 미적재
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void findSession_convertsKstAcrossYearBoundary() {
        calendarStore.replaceSessionsByMonth(2026, 12, List.of(day("2026-12-31", "09:30", "16:00")));
        assertThat(calendarStore.findSession(LocalDate.parse("2027-01-01"))).contains(
                times("2026-12-31T14:30:00Z", "2026-12-31T21:00:00Z"));
        assertThatThrownBy(() -> calendarStore.findSession(LocalDate.parse("2027-01-02")))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void refreshesAreCompleteAndMonthRefreshReplacesHolidayWithSession() {
        calendarStore.replaceSessionsByYear(2026, List.of(day("2026-07-02", "09:30", "16:00")));
        assertThat(calendarStore.hasCompleteSessionsForYear(2026)).isTrue();
        assertThat(calendarStore.findYearsWithHolidays()).contains(2026);
        assertThat(calendarStore.findHolidaysForMonth(2026, 7)).contains(LocalDate.parse("2026-07-03"));
        calendarStore.replaceSessionsByMonth(2026, 7, List.of(day("2026-07-03", "09:30", "13:00")));
        assertThat(calendarStore.findSession(LocalDate.parse("2026-07-03"))).isEmpty();
        assertThat(calendarStore.findSession(LocalDate.parse("2026-07-04"))).contains(
                times("2026-07-03T13:30:00Z", "2026-07-03T17:00:00Z"));
        assertThat(calendarStore.findHolidaysForMonth(2026, 7)).doesNotContain(LocalDate.parse("2026-07-03"));
        assertThat(calendarStore.hasCompleteSessionsForYear(2026)).isTrue();
    }

    @Test
    void invalidRefreshIsRejectedBeforeExistingDataIsChanged() {
        calendarStore.replaceSessionsByMonth(2026, 11, List.of(day("2026-11-27", "09:30", "13:00")));
        assertThatThrownBy(() -> calendarStore.replaceSessionsByMonth(2026, 11, List.of(
                day("2026-11-27", "09:30", "13:00"), day("2026-12-01", "09:30", "16:00"))))
                .isInstanceOf(IllegalStateException.class);
        assertThat(calendarStore.findSession(LocalDate.parse("2026-11-28"))).contains(
                times("2026-11-27T14:30:00Z", "2026-11-27T18:00:00Z"));
        assertThat(calendarStore.findHolidaysForMonth(2026, 11)).contains(LocalDate.parse("2026-11-26"));
    }

    @Test
    void corruptedStoredSessionFailsClosedAndTriggersBackfill() {
        calendarStore.replaceSessionsByYear(2026, List.of(day("2026-03-06", "09:30", "16:00")));
        LocalDate saturday = LocalDate.parse("2026-03-07");
        sessionRepository.saveAndFlush(UsMarketSessionEntity.of(saturday,
                Instant.parse("2026-03-07T14:30:00Z"), Instant.parse("2026-03-07T21:00:00Z")));

        assertThat(calendarStore.hasCompleteSessionsForYear(2026)).isFalse();
        assertThatThrownBy(() -> calendarStore.findSession(LocalDate.parse("2026-03-08")))
                .isInstanceOf(IllegalStateException.class);
    }

    private static MarketCalendarTradingDay day(String date, String open, String close) {
        return new MarketCalendarTradingDay(LocalDate.parse(date), LocalTime.parse(open), LocalTime.parse(close));
    }

    // 해당 월 평일 중 holidays를 뺀 전부를 정규장 거래일로 적재한다
    private void loadMonth(int year, int month, LocalDate... holidays) {
        LocalDate start = LocalDate.of(year, month, 1);
        calendarStore.replaceSessionsByMonth(year, month, regularDays(start, start.withDayOfMonth(start.lengthOfMonth()), holidays));
    }

    // 해당 연도 평일 중 holidays를 뺀 전부를 정규장 거래일로 적재한다
    private void loadYear(int year, LocalDate... holidays) {
        calendarStore.replaceSessionsByYear(year, regularDays(LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31), holidays));
    }

    private static List<MarketCalendarTradingDay> regularDays(LocalDate start, LocalDate end, LocalDate... holidays) {
        Set<LocalDate> closed = Set.of(holidays);
        return start.datesUntil(end.plusDays(1))
                .filter(d -> d.getDayOfWeek() != DayOfWeek.SATURDAY && d.getDayOfWeek() != DayOfWeek.SUNDAY && !closed.contains(d))
                .map(d -> new MarketCalendarTradingDay(d, LocalTime.of(9, 30), LocalTime.of(16, 0)))
                .toList();
    }

    private static MarketSessionTimes times(String open, String close) {
        return new MarketSessionTimes(Instant.parse(open), Instant.parse(close));
    }
}
