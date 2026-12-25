package com.kista.api.market.application.service;

import com.kista.api.market.domain.model.CandleUnavailableException;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.domain.model.BrokerCredentialException;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.domain.model.MarketSessionTimes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MarketHolidayServiceTest {

    @Mock MarketCalendarPort marketCalendarPort;
    @Mock MarketDataClient marketData;

    // 2026-07-20(월) 12:00 KST 고정
    private MarketHolidayService target() {
        Clock clock = Clock.fixed(Instant.parse("2026-07-20T03:00:00Z"), TimeZones.KST);
        return new MarketHolidayService(marketCalendarPort, marketData, clock);
    }

    @Test
    void getMonthlyHolidays_포트에_그대로_위임한다() {
        when(marketCalendarPort.findHolidaysForMonth(2026, 1)).thenReturn(List.of(LocalDate.of(2026, 1, 1)));

        List<LocalDate> result = target().getMonthlyHolidays(2026, 1);

        assertThat(result).containsExactly(LocalDate.of(2026, 1, 1));
    }

    @Test
    void getMonthlyHolidays_범위_밖_월은_IAE로_거절하고_포트를_부르지_않는다() {
        assertThatThrownBy(() -> target().getMonthlyHolidays(2026, 13)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> target().getMonthlyHolidays(2026, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> target().getMonthlyHolidays(900_000_000, 1)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(marketCalendarPort);
    }

    // 허용 종목·창 캐시·잘라내기는 MarketCandleWindowTest
    @Test
    void getDailyCandles_기간이_5년을_넘거나_역전이면_조회_없이_거절한다() {
        MarketHolidayService target = target();
        LocalDate to = LocalDate.of(2026, 7, 20);

        assertThatThrownBy(() -> target.getDailyCandles("SOXL", to.minusYears(5).minusDays(1), to))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("조회 기간은 최대 5년입니다.");
        assertThatThrownBy(() -> target.getDailyCandles("SOXL", to.plusDays(1), to))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(marketData);
    }

    @Test
    void getDailyCandles_증권사_키_무효는_CandleUnavailableException으로_바꾼다() {
        when(marketData.dailyCandles(any(), any())).thenThrow(new BrokerCredentialException());

        assertThatThrownBy(() -> target().getDailyCandles("QQQ", 200))
                .isInstanceOf(CandleUnavailableException.class)
                .hasMessage("증권사 API 조회에 실패했습니다. 잠시 후 다시 시도해주세요.");
    }

    @Test
    void currentTradeDateKst_마감_30분_전이면_오늘이고_거래일_여부는_포트에_위임한다() {
        when(marketCalendarPort.findSession(LocalDate.of(2026, 7, 20))).thenReturn(Optional.of(new MarketSessionTimes(Instant.parse("2026-07-20T13:30:00Z"), Instant.parse("2026-07-20T20:00:00Z"))));
        when(marketCalendarPort.isMarketOpen(LocalDate.of(2026, 7, 20))).thenReturn(true);
        MarketHolidayService target = target();

        LocalDate tradeDate = target.currentTradeDateKst();

        assertThat(tradeDate).isEqualTo(LocalDate.of(2026, 7, 20));
        assertThat(target.isTradingDay(tradeDate)).isTrue();
    }
}
