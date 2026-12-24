package com.kista.tradingcore.calendar.application.service;

import com.kista.tradingcore.calendar.adapter.out.alpaca.AlpacaCalendarAdapter;
import com.kista.tradingcore.calendar.adapter.out.persistence.MarketCalendarStore;
import com.kista.tradingcore.calendar.domain.model.MarketCalendarTradingDay;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.YearMonth;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MarketCalendarRefreshServiceTest {

    private static final int YEAR = 2026;

    private final AlpacaCalendarAdapter adapter = mock(AlpacaCalendarAdapter.class);
    private final MarketCalendarStore store = mock(MarketCalendarStore.class);
    private final MarketCalendarRefreshService service = new MarketCalendarRefreshService(adapter, store);

    @Test
    void 조회한_거래일을_연도와_월_범위로_저장한다() {
        List<MarketCalendarTradingDay> yearDays = days(LocalDate.of(YEAR, 3, 2));
        List<MarketCalendarTradingDay> monthDays = days(LocalDate.of(2028, 2, 1));
        when(adapter.fetchTradingDays(LocalDate.of(YEAR, 1, 1), LocalDate.of(YEAR, 12, 31))).thenReturn(yearDays);
        when(adapter.fetchTradingDays(LocalDate.of(2028, 2, 1), LocalDate.of(2028, 2, 29))).thenReturn(monthDays); // 윤년 말일

        service.refreshYears(YEAR, 1);
        service.refreshMonths(List.of(YearMonth.of(2028, 2)));

        verify(store).replaceSessionsByYear(YEAR, yearDays);
        verify(store).replaceSessionsByMonth(2028, 2, monthDays);
    }

    @Test
    void 적재된_연도는_건너뛰고_없는_연도만_받는다() {
        present(YEAR);

        assertThat(service.allYearsPresent(YEAR, 3)).isFalse();
        service.refreshMissingYears(YEAR, 3);

        verifyYearRefreshed(YEAR, false);
        verifyYearRefreshed(YEAR + 1, true);
        verifyYearRefreshed(YEAR + 2, true);
    }

    @Test
    void 모두_적재됐으면_true다() {
        present(YEAR);
        present(YEAR + 1);
        present(YEAR + 2);

        assertThat(service.allYearsPresent(YEAR, 3)).isTrue();
    }

    @Test
    void 적재_여부를_읽지_못하면_갱신하도록_false다() {
        when(store.findYearsWithHolidays()).thenThrow(new IllegalStateException("DB 오류"));

        assertThat(service.allYearsPresent(YEAR, 3)).isFalse();
    }

    @Test
    void 과거_연도와_세션이_빠진_연도도_채운다() {
        when(store.findYearsWithHolidays()).thenReturn(List.of(YEAR - 1, YEAR));
        when(store.countByYear(YEAR - 1)).thenReturn(10L); // 휴장일만 있고 세션이 불완전하다
        when(store.countByYear(YEAR)).thenReturn(10L);
        present(YEAR + 1);
        present(YEAR + 2);

        service.refreshMissingYears(YEAR, 3);

        verifyYearRefreshed(YEAR - 1, true);
        verifyYearRefreshed(YEAR, true);
        verifyYearRefreshed(YEAR + 1, false);
        verifyYearRefreshed(YEAR + 2, false);
    }

    @Test
    void 한_연도가_실패해도_나머지를_받고_실패를_던진다() {
        when(store.findYearsWithHolidays()).thenReturn(List.of(YEAR - 1));
        when(adapter.fetchTradingDays(eq(LocalDate.of(YEAR - 1, 1, 1)), any())).thenThrow(new IllegalStateException("provider failure"));

        assertThatThrownBy(() -> service.refreshMissingYears(YEAR, 3)).isInstanceOf(IllegalStateException.class);

        verifyYearRefreshed(YEAR - 1, false); // 조회가 실패하면 저장하지 않는다
        verifyYearRefreshed(YEAR, true);
        verifyYearRefreshed(YEAR + 1, true);
        verifyYearRefreshed(YEAR + 2, true);
    }

    @Test
    void 연간_갱신은_적재_여부를_보지_않는다() {
        service.refreshYears(YEAR, 3);

        verifyYearRefreshed(YEAR, true);
        verifyYearRefreshed(YEAR + 1, true);
        verifyYearRefreshed(YEAR + 2, true);
        verify(store, never()).countByYear(anyInt());
    }

    @Test
    void 첫_달이_실패해도_다음_달을_받고_실패한_달만_알린다() {
        when(adapter.fetchTradingDays(eq(LocalDate.of(2026, 12, 1)), any())).thenThrow(new IllegalStateException("Alpaca 오류"));

        assertThatThrownBy(() -> service.refreshMonths(List.of(YearMonth.of(2026, 12), YearMonth.of(2027, 1))))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("2026-12").hasMessageContaining("Alpaca 오류").hasMessageNotContaining("2027-01");

        verify(store, never()).replaceSessionsByMonth(eq(2026), eq(12), any());
        verify(store).replaceSessionsByMonth(eq(2027), eq(1), any());
    }

    private void present(int year) {
        when(store.countByYear(year)).thenReturn(10L);
        when(store.hasCompleteSessionsForYear(year)).thenReturn(true);
    }

    private void verifyYearRefreshed(int year, boolean refreshed) {
        verify(store, refreshed ? times(1) : never()).replaceSessionsByYear(eq(year), any());
    }

    private static List<MarketCalendarTradingDay> days(LocalDate date) {
        return List.of(new MarketCalendarTradingDay(date, LocalTime.of(9, 30), LocalTime.of(16, 0)));
    }
}
