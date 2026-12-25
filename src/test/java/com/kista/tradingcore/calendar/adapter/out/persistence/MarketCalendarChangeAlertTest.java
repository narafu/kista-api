package com.kista.tradingcore.calendar.adapter.out.persistence;

import com.kista.shared.support.DataJpaTestBase;
import com.kista.shared.support.FixedClockTestConfig;
import com.kista.tradingcore.calendar.application.event.MarketCalendarChangedEvent;
import com.kista.tradingcore.calendar.domain.model.MarketCalendarTradingDay;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

// 이미 적재된 오늘 이후 날짜의 개장 여부·시각이 바뀔 때만 알림 이벤트가 나가는지 검증
@Import(MarketCalendarStore.class)
@RecordApplicationEvents
@Execution(ExecutionMode.SAME_THREAD) // @DataJpaTest + parallel execution — 트랜잭션 경합 방지
class MarketCalendarChangeAlertTest extends DataJpaTestBase {

    // 고정 시각의 다음 달 — 전부 오늘 이후다
    private static final LocalDate MONTH = LocalDate.now(FixedClockTestConfig.FIXED).plusMonths(1).withDayOfMonth(1);
    private static final LocalDate MONDAY = MONTH.with(TemporalAdjusters.firstInMonth(DayOfWeek.MONDAY));

    @Autowired MarketCalendarStore calendarStore;
    @Autowired ApplicationEvents events;

    @Test
    void 처음_적재와_같은_내용의_재적재는_알리지_않는다() {
        replace(MONTH, weekdays(MONTH));
        replace(MONTH, weekdays(MONTH));

        assertThat(messages()).isEmpty();
    }

    @Test
    void 개장일이_휴장으로_바뀌면_알린다() {
        replace(MONTH, weekdays(MONTH));
        List<MarketCalendarTradingDay> partial = weekdays(MONTH);
        partial.removeIf(day -> day.date().equals(MONDAY));
        replace(MONTH, partial);

        assertThat(messages()).singleElement().asString().contains(MONDAY + ": 09:30~16:00에서 휴장(으)로").doesNotContain("외 ");
    }

    @Test
    void 휴장일이_개장으로_바뀌거나_마감_시각이_달라져도_알린다() {
        List<MarketCalendarTradingDay> before = weekdays(MONTH);
        before.removeIf(day -> day.date().equals(MONDAY));
        replace(MONTH, before);
        List<MarketCalendarTradingDay> after = weekdays(MONTH);
        LocalDate tuesday = MONDAY.plusDays(1);
        after.replaceAll(day -> day.date().equals(tuesday)
                ? new MarketCalendarTradingDay(tuesday, LocalTime.of(9, 30), LocalTime.of(13, 0)) : day);
        replace(MONTH, after);

        assertThat(messages()).singleElement().asString()
                .contains(MONDAY + ": 휴장에서 09:30~16:00(으)로", tuesday + ": 09:30~16:00에서 09:30~13:00(으)로");
    }

    @Test
    void 많이_바뀌면_열흘만_적고_나머지는_일수로_적는다() {
        replace(MONTH, weekdays(MONTH));
        replace(MONTH, List.of(weekdays(MONTH).getFirst())); // 첫 거래일만 담긴 부분 응답
        int changed = weekdays(MONTH).size() - 1;

        assertThat(messages()).singleElement().asString().endsWith("\n외 " + (changed - 10) + "일");
        assertThat(messages().getFirst().lines().filter(line -> line.contains("에서 휴장"))).hasSize(10);
    }

    @Test
    void 오늘_밤_세션은_알리고_어제_세션은_알리지_않는다() {
        LocalDate today = LocalDate.now(FixedClockTestConfig.FIXED);
        LocalDate month = today.withDayOfMonth(1);
        replace(month, weekdays(month));
        List<MarketCalendarTradingDay> after = weekdays(month);
        after.removeIf(day -> day.date().equals(today) || day.date().equals(today.minusDays(1)));
        replace(month, after);

        assertThat(messages()).singleElement().asString().contains(today + ": ").doesNotContain(today.minusDays(1) + ": ");
    }

    @Test
    void 지난_날짜의_변경은_알리지_않는다() {
        LocalDate lastMonth = MONTH.minusMonths(2);
        replace(lastMonth, weekdays(lastMonth));
        replace(lastMonth, List.of(weekdays(lastMonth).getFirst()));

        assertThat(messages()).isEmpty();
    }

    private void replace(LocalDate month, List<MarketCalendarTradingDay> days) {
        calendarStore.replaceSessionsByMonth(month.getYear(), month.getMonthValue(), days);
    }

    private List<String> messages() {
        return events.stream(MarketCalendarChangedEvent.class).map(MarketCalendarChangedEvent::message).toList();
    }

    // 그 달의 평일 전체를 정규장으로
    private static List<MarketCalendarTradingDay> weekdays(LocalDate month) {
        List<MarketCalendarTradingDay> days = new ArrayList<>();
        month.datesUntil(month.plusMonths(1)).filter(date -> date.getDayOfWeek().getValue() <= 5)
                .forEach(date -> days.add(new MarketCalendarTradingDay(date, LocalTime.of(9, 30), LocalTime.of(16, 0))));
        return days;
    }
}
