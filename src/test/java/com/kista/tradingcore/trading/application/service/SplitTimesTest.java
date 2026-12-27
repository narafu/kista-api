package com.kista.tradingcore.trading.application.service;

import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.domain.model.MarketSessionTimes;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;

class SplitTimesTest {

    private static final LocalDate MONDAY = LocalDate.of(2026, 11, 16);
    private static final LocalDate FRIDAY = LocalDate.of(2026, 11, 13);
    private static final LocalDate THURSDAY = LocalDate.of(2026, 11, 12);

    // 평일은 뉴욕 09:30~16:00, holidays는 휴장, earlyCloses는 그 시각에 마감하는 캘린더(날짜는 미국 세션일)
    static MarketCalendarPort calendar(Set<LocalDate> holidays, Map<LocalDate, LocalTime> earlyCloses) {
        MarketCalendarPort calendar = mock(MarketCalendarPort.class);
        lenient().when(calendar.usSessionDateOf(any())).thenAnswer(call -> call.<LocalDate>getArgument(0).minusDays(1));
        lenient().when(calendar.kstTradeDateOf(any())).thenAnswer(call -> call.<LocalDate>getArgument(0).plusDays(1));
        lenient().when(calendar.findSession(any())).thenAnswer(call -> {
            LocalDate usDate = call.<LocalDate>getArgument(0).minusDays(1);
            if (usDate.getDayOfWeek() == DayOfWeek.SATURDAY || usDate.getDayOfWeek() == DayOfWeek.SUNDAY || holidays.contains(usDate)) {
                return Optional.empty();
            }
            return Optional.of(new MarketSessionTimes(at(usDate, LocalTime.of(9, 30)), at(usDate, earlyCloses.getOrDefault(usDate, LocalTime.of(16, 0)))));
        });
        lenient().when(calendar.isMarketOpen(any())).thenAnswer(call -> calendar.findSession(call.getArgument(0)).isPresent());
        return calendar;
    }

    private static Instant at(LocalDate usDate, LocalTime time) {
        return usDate.atTime(time).atZone(TimeZones.NY).toInstant();
    }

    @Test
    void 분할일이_월요일이면_금요일_마감에_발효한다() {
        assertThat(new SplitTimes(calendar(Set.of(), Map.of())).effectiveAt(MONDAY)).isEqualTo(at(FRIDAY, LocalTime.of(16, 0)));
    }

    @Test
    void 전날이_휴장이면_그_전_거래일_마감에_발효한다() {
        assertThat(new SplitTimes(calendar(Set.of(FRIDAY), Map.of())).effectiveAt(MONDAY)).isEqualTo(at(THURSDAY, LocalTime.of(16, 0)));
    }

    @Test
    void 조기_폐장일이면_실제_마감_시각을_쓴다() {
        SplitTimes times = new SplitTimes(calendar(Set.of(), Map.of(FRIDAY, LocalTime.of(13, 0), MONDAY, LocalTime.of(13, 0))));
        assertThat(times.effectiveAt(MONDAY)).isEqualTo(at(FRIDAY, LocalTime.of(13, 0)));
        assertThat(times.settledAt(MONDAY)).isEqualTo(at(MONDAY, LocalTime.of(13, 0)));
    }

    @Test
    void 첫_거래일은_분할일의_KST_거래일이다() {
        assertThat(new SplitTimes(calendar(Set.of(), Map.of())).firstTradeDate(MONDAY)).isEqualTo(LocalDate.of(2026, 11, 17));
    }

    @Test
    void 분할일이_휴장일이면_종료_시각을_추정하지_않는다() {
        assertThatThrownBy(() -> new SplitTimes(calendar(Set.of(MONDAY), Map.of())).settledAt(MONDAY)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void 조회_시작은_휴장일을_뺀_10번째_앞_세션이다() {
        assertThat(new SplitTimes(calendar(Set.of(), Map.of())).lookbackStart(MONDAY)).isEqualTo(LocalDate.of(2026, 11, 2));
        assertThat(new SplitTimes(calendar(Set.of(FRIDAY), Map.of())).lookbackStart(MONDAY)).isEqualTo(LocalDate.of(2026, 10, 30));
    }

    @Test
    void 직전_세션_마감_시각부터_발효로_본다() {
        SplitTimes times = new SplitTimes(calendar(Set.of(), Map.of()));
        Instant effectiveAt = at(FRIDAY, LocalTime.of(16, 0));

        assertThat(times.isEffective(MONDAY, effectiveAt.minusSeconds(1))).isFalse();
        assertThat(times.isEffective(MONDAY, effectiveAt)).isTrue();
    }

    @Test
    void 멀리_앞선_분할과_오래_지난_분할은_캘린더_없이_판정한다() {
        MarketCalendarPort missing = calendar(Set.of(), Map.of());
        doThrow(new IllegalStateException("시장 세션 미적재")).when(missing).findSession(any());
        SplitTimes times = new SplitTimes(missing);
        Instant now = at(MONDAY, LocalTime.NOON);

        assertThat(times.isEffective(MONDAY.plusDays(8), now)).isFalse();
        assertThatThrownBy(() -> times.isEffective(MONDAY.plusDays(7), now)).hasMessage("시장 세션 미적재");
        assertThatThrownBy(() -> times.isEffective(MONDAY.minusDays(25), now)).hasMessage("시장 세션 미적재");
        assertThat(times.isEffective(MONDAY.minusDays(26), now)).isTrue();
    }

    // 2001년 9월처럼 월요일 마감 뒤 휴장이 다음 월요일 개장까지 이어져도 앞당겨 "발효 전"으로 답하지 않는다
    @Test
    void 가장_긴_휴장_앞에서도_직전_세션_마감에_발효한다() {
        Set<LocalDate> closed = Set.of(LocalDate.of(2026, 11, 10), LocalDate.of(2026, 11, 11), THURSDAY, FRIDAY);
        SplitTimes times = new SplitTimes(calendar(closed, Map.of()));

        assertThat(times.isEffective(MONDAY, at(LocalDate.of(2026, 11, 9), LocalTime.of(16, 0)))).isTrue();
    }
}
