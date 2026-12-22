package com.kista.api.market.application.service;

import com.kista.api.market.domain.model.CandleUnavailableException;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.domain.model.BrokerCandle;
import com.kista.tradingcore.broker.domain.model.BrokerCredentialException;
import com.kista.tradingcore.broker.domain.model.DailyCandleQuery;
import com.kista.tradingcore.broker.domain.model.DailyCandleQuery.Adjustment;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.domain.model.MarketSessionTimes;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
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

    @Test
    void getDailyCandles_최신_count를_RAW_조회로_위임한다() {
        BrokerCandle candle = new BrokerCandle(LocalDate.of(2026, 1, 2), BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN, 100L);
        when(marketData.dailyCandles("QQQ", DailyCandleQuery.latest(200, Adjustment.RAW))).thenReturn(List.of(candle));

        List<BrokerCandle> result = target().getDailyCandles("QQQ", 200);

        assertThat(result).containsExactly(candle);
    }

    @Test
    void getDailyCandles_count는_1에서_600으로_clamp한다() {
        target().getDailyCandles("QQQ", 5000);
        target().getDailyCandles("QQQ", 0);

        verify(marketData).dailyCandles("QQQ", DailyCandleQuery.latest(600, Adjustment.RAW));
        verify(marketData).dailyCandles("QQQ", DailyCandleQuery.latest(1, Adjustment.RAW));
    }

    @Test
    void getDailyCandles_기간이_5년을_넘거나_역전이면_거절한다() {
        MarketHolidayService target = target();
        LocalDate to = LocalDate.of(2026, 10, 14);

        assertThatThrownBy(() -> target.getDailyCandles("SOXL", to.minusYears(5).minusDays(1), to))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> target.getDailyCandles("SOXL", to.plusDays(1), to))
                .isInstanceOf(IllegalArgumentException.class);
        target.getDailyCandles("SOXL", to.minusYears(5), to);
        verify(marketData).dailyCandles("SOXL", DailyCandleQuery.range(to.minusYears(5), to, Adjustment.RAW));
    }

    @Test
    void getDailyCandles_콤마가_든_종목은_조회_없이_거절하고_QQQ_BRK_B는_통과한다() {
        MarketHolidayService target = target();
        LocalDate to = LocalDate.of(2026, 10, 14);

        assertThatThrownBy(() -> target.getDailyCandles("SOXL,TQQQ", 200))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("종목 코드 형식이 올바르지 않습니다.");
        assertThatThrownBy(() -> target.getDailyCandles("SOXL,TQQQ", to.minusDays(5), to))
                .isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(marketData);
        target.getDailyCandles("QQQ", 200);
        target.getDailyCandles("BRK.B", 200);
        verify(marketData).dailyCandles("QQQ", DailyCandleQuery.latest(200, Adjustment.RAW));
        verify(marketData).dailyCandles("BRK.B", DailyCandleQuery.latest(200, Adjustment.RAW));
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
