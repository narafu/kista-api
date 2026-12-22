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
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.regex.Pattern;

// 미국 시장 캘린더·시세 조회 (계좌 무관 공용)
@Slf4j
@Service
@RequiredArgsConstructor
public class MarketHolidayService {

    private static final Pattern SYMBOL_FORMAT = Pattern.compile("^[A-Z][A-Z0-9.]{0,9}$"); // 단일 종목 코드 — trading-core MarketDataClient와 같은 형식
    private static final int MAX_RANGE_YEARS = 5; // 기간 캔들 조회 최대 기간

    private static final int MAX_LATEST_COUNT = 600; // 일봉 개수 상한 — 캐시 키·Alpaca 호출 폭주 방지
    private static final String UNAVAILABLE_DETAIL = "증권사 API 조회에 실패했습니다. 잠시 후 다시 시도해주세요."; // 503 사용자 노출 고정 문구

    private final MarketCalendarPort marketCalendarPort; // 휴장일·세션 조회 (calendar)
    private final MarketDataClient marketData;           // 공용 시세 일봉 조회 (broker)
    private final Clock clock;                           // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    public List<LocalDate> getMonthlyHolidays(int year, int month) {
        // 범위 밖 연·월은 LocalDate.of·DB date 범위 오류(500) 대신 400으로 돌려준다
        if (month < 1 || month > 12 || year < 1 || year > 9999) {
            throw new IllegalArgumentException("연도·월 값이 올바르지 않습니다.");
        }
        return marketCalendarPort.findHolidaysForMonth(year, month);
    }

    // 현재 KST 거래일 — 배치·미리보기와 같은 실제 마감 30분 전 경계(조기 마감 반영)
    public LocalDate currentTradeDateKst() {
        ZonedDateTime nowKst = ZonedDateTime.now(clock).withZoneSameInstant(TimeZones.KST);
        return MarketSessionTimes.nextTradeDate(nowKst, marketCalendarPort.findSession(nowKst.toLocalDate()));
    }

    // 그 거래일에 미국 장이 열리는지(휴장일·주말이면 false)
    public boolean isTradingDay(LocalDate tradeDateKst) {
        return marketCalendarPort.isMarketOpen(tradeDateKst);
    }

    // 일봉만 지원 — count는 1~600으로 clamp (broker가 200봉 단위 페이징)
    public List<BrokerCandle> getDailyCandles(String symbol, int count) {
        requireSymbol(symbol);
        return loadCandles(symbol, DailyCandleQuery.latest(Math.clamp(count, 1, MAX_LATEST_COUNT), Adjustment.RAW));
    }

    // from~to(양끝 포함) 일봉 — 200봉 한도 없음
    public List<BrokerCandle> getDailyCandles(String symbol, LocalDate from, LocalDate to) {
        requireSymbol(symbol);
        // 역전 기간은 400 (ProblemDetailExceptionHandler의 IllegalArgumentException 매핑)
        if (from.isAfter(to)) throw new IllegalArgumentException("시작일은 종료일보다 늦을 수 없습니다.");
        // 공개 엔드포인트 — 기간 상한으로 요청당 Toss 페이징 호출 수를 묶는다(5년 ≈ 7회)
        if (from.isBefore(to.minusYears(MAX_RANGE_YEARS)))
            throw new IllegalArgumentException("조회 기간은 최대 " + MAX_RANGE_YEARS + "년입니다.");
        // 차트는 조정 없는 원시가(RAW)
        return loadCandles(symbol, DailyCandleQuery.range(from, to, Adjustment.RAW));
    }

    // 서버 시세 조회용 증권사 키 무효는 사용자가 고칠 수 없는 서버 장애라 503으로 바꾼다 — 키 만료를 놓치지 않게 log.error로 남기고 고정 문구를 쓴다.
    // 증권사 API 실패(BrokerApiException)는 그대로 올려 BrokerProblemDetails가 보고와 함께 503으로 응답한다
    private List<BrokerCandle> loadCandles(String symbol, DailyCandleQuery query) {
        try {
            return marketData.dailyCandles(symbol, query);
        } catch (BrokerCredentialException e) {
            log.error("캔들 조회용 증권사 키가 유효하지 않습니다: symbol={}", symbol, e);
            throw new CandleUnavailableException(UNAVAILABLE_DETAIL);
        }
    }

    // 공개 엔드포인트 — 다종목 주입(콤마 등)을 시세 조회로 넘기기 전에 400으로 막는다
    private static void requireSymbol(String symbol) {
        if (symbol == null || !SYMBOL_FORMAT.matcher(symbol).matches()) throw new IllegalArgumentException("종목 코드 형식이 올바르지 않습니다.");
    }
}
