package com.kista.api.market.application.service;

import com.kista.api.market.domain.model.CandleUnavailableException;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.platform.cache.TtlResultCache;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.domain.model.BrokerApiException;
import com.kista.tradingcore.broker.domain.model.BrokerCandle;
import com.kista.tradingcore.broker.domain.model.BrokerCredentialException;
import com.kista.tradingcore.broker.domain.model.DailyCandleQuery;
import com.kista.tradingcore.broker.domain.model.DailyCandleQuery.Adjustment;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.domain.model.MarketSessionTimes;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;
import java.util.stream.Stream;

// 미국 시장 캘린더·시세 조회 (계좌 무관 공용)
@Slf4j
@Service
public class MarketHolidayService {

    // kista-ui 대시보드 차트가 부르는 종목 — 차트에 종목을 더하면 여기에 먼저 넣고 api를 먼저 배포한다
    private static final List<String> CHART_SYMBOLS = List.of("QQQ", "SOXX", "SPY", "DIA", "IBIT", "ETHA", "GLD", "USO", "VIXY", "UUP", "IEF", "HYG");
    // 캔들을 조회할 수 있는 종목(전략 종목 + 차트 종목) — 공개 경로라 아무 종목이나 시세 조회로 넘기지 않는다
    private static final Set<String> CANDLE_SYMBOLS = Stream.concat(
            Arrays.stream(StrategyTicker.values()).map(Enum::name), CHART_SYMBOLS.stream()).collect(Collectors.toUnmodifiableSet());

    private static final int MAX_RANGE_YEARS = 5; // 기간 캔들 조회 최대 기간
    private static final int MAX_LATEST_COUNT = 600; // 일봉 개수 상한
    private static final Duration CANDLES_TTL = Duration.ofHours(1);            // 정상 일봉 캐시
    private static final Duration EMPTY_CANDLES_TTL = Duration.ofMinutes(10);   // 빈 결과 캐시
    private static final Duration FAILURE_COOLDOWN = Duration.ofMinutes(1);     // 조회 실패 뒤 다시 부르지 않는 시간
    private static final String UNAVAILABLE_DETAIL = "증권사 API 조회에 실패했습니다. 잠시 후 다시 시도해주세요."; // 503 사용자 노출 고정 문구

    private final MarketCalendarPort marketCalendarPort; // 휴장일·세션 조회 (calendar)
    private final MarketDataClient marketData;           // 공용 시세 일봉 조회 (broker)
    private final Clock clock;                           // 현재 시각 기준 — 테스트에서 Clock.fixed 주입
    private final TtlResultCache candleWindows;          // 종목·조정 방식별 최근 5년 일봉(키는 허용 종목 × 2라 크기가 고정)
    private final Map<String, Instant> retryAfter = new ConcurrentHashMap<>(); // 조회에 실패한 종목을 다시 불러도 되는 시각

    public MarketHolidayService(MarketCalendarPort marketCalendarPort, MarketDataClient marketData, Clock clock) {
        this.marketCalendarPort = marketCalendarPort;
        this.marketData = marketData;
        this.clock = clock;
        this.candleWindows = new TtlResultCache(clock);
    }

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

    // 최신 count개 일봉(오름차순) — count는 1~600으로 clamp. 대시보드 차트용이라 분할 조정가(SPLIT)다(원시가면 분할일에 캔들이 끊기고 SMA·RSI가 급락으로 계산된다)
    public List<BrokerCandle> getDailyCandles(String symbol, int count) {
        requireSymbol(symbol);
        List<BrokerCandle> window = candleWindow(symbol, Adjustment.SPLIT);
        return window.subList(Math.max(0, window.size() - Math.clamp(count, 1, MAX_LATEST_COUNT)), window.size());
    }

    // from~to(양끝 포함) 일봉 — 개수 한도 없음. 관리자 PRIVACY 매매표 차트가 당시 주문가와 비교하므로 조정 없는 원시가(RAW)다
    public List<BrokerCandle> getDailyCandles(String symbol, LocalDate from, LocalDate to) {
        requireSymbol(symbol);
        // 역전 기간은 400 (ProblemDetailExceptionHandler의 IllegalArgumentException 매핑)
        if (from.isAfter(to)) throw new IllegalArgumentException("시작일은 종료일보다 늦을 수 없습니다.");
        if (from.isBefore(to.minusYears(MAX_RANGE_YEARS)))
            throw new IllegalArgumentException("조회 기간은 최대 " + MAX_RANGE_YEARS + "년입니다.");
        if (from.isBefore(windowStart()))
            throw new IllegalArgumentException("조회 시작일은 최근 " + MAX_RANGE_YEARS + "년 이내여야 합니다.");
        return candleWindow(symbol, Adjustment.RAW).stream()
                .filter(candle -> !candle.date().isBefore(from) && !candle.date().isAfter(to)).toList();
    }

    // 창의 시작일 — 5년 전 달의 한 달 앞 1일. 달 단위로 고정해 MarketDataClient 캐시 키가 날마다 늘지 않고,
    // 종료일이 며칠 전인 5년 기간(관리자 매매표 차트)도 창 안에 든다
    private LocalDate windowStart() {
        return LocalDate.now(clock.withZone(TimeZones.NY)).minusYears(MAX_RANGE_YEARS).minusMonths(1).withDayOfMonth(1);
    }

    // 종목·조정 방식마다 창 하나만 받아 두고 기간·개수는 메모리에서 자른다 — 요청 조건을 바꿔 가며 불러도 시세 호출이 늘지 않는다.
    // 끝을 비워 진행 중인 당일 봉까지 받는다
    private List<BrokerCandle> candleWindow(String symbol, Adjustment adjustment) {
        return candleWindows.getOrCompute(new WindowKey(symbol, adjustment),
                candles -> candles.isEmpty() ? EMPTY_CANDLES_TTL : CANDLES_TTL, () -> loadWindow(symbol, adjustment));
    }

    // 증권사 API 실패(BrokerApiException)는 처음 한 번만 그대로 올려 BrokerProblemDetails가 보고와 함께 503으로 응답하고,
    // 그 뒤 1분은 시세를 부르지 않고 보고 없는 503으로 답한다(배치가 같은 Alpaca 키의 호출 한도를 나눠 쓴다)
    private List<BrokerCandle> loadWindow(String symbol, Adjustment adjustment) {
        Instant retryAt = retryAfter.get(symbol);
        if (retryAt != null && clock.instant().isBefore(retryAt)) throw new CandleUnavailableException(UNAVAILABLE_DETAIL);
        try {
            return marketData.dailyCandles(symbol, new DailyCandleQuery(windowStart(), null, null, adjustment));
        } catch (BrokerApiException e) {
            retryAfter.put(symbol, clock.instant().plus(FAILURE_COOLDOWN));
            throw e;
        } catch (BrokerCredentialException e) {
            // 서버 시세 키 무효는 사용자가 고칠 수 없는 서버 장애라 503으로 바꾼다 — 키 만료를 놓치지 않게 log.error로 남긴다
            retryAfter.put(symbol, clock.instant().plus(FAILURE_COOLDOWN));
            log.error("캔들 조회용 증권사 키가 유효하지 않습니다: symbol={}", symbol, e);
            throw new CandleUnavailableException(UNAVAILABLE_DETAIL);
        }
    }

    // 창 캐시 키
    private record WindowKey(String symbol, Adjustment adjustment) {}

    private static void requireSymbol(String symbol) {
        if (!CANDLE_SYMBOLS.contains(symbol)) throw new IllegalArgumentException("지원하지 않는 종목입니다.");
    }
}
