package com.kista.api.market;

import com.kista.api.benchmark.domain.model.EtfBenchmarkSymbol;
import com.kista.api.market.application.service.MarketHolidayService;
import com.kista.api.market.domain.model.CandleUnavailableException;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.platform.alpaca.AlpacaProperties;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.domain.model.DailyCandleQuery;
import com.kista.tradingcore.broker.domain.model.DailyCandleQuery.Adjustment;
import com.kista.tradingcore.broker.domain.model.MarketDataApiException;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.ClientHttpRequest;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import org.springframework.web.util.UriComponentsBuilder;

import java.io.IOException;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

// 공개 캔들 조회가 Alpaca를 종목·조정 방식마다 한 번만 부르는지 실제 MarketDataClient와 가짜 Alpaca 서버로 확인한다
// HTTP 타입을 쓰므로 application.service가 아니라 모듈 루트에 둔다(HexagonalArchitectureTest)
class MarketCandleWindowTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 7, 20); // 뉴욕 기준 오늘(월)

    private final MutableClock clock = new MutableClock(Instant.parse("2026-07-20T16:00:00Z")); // 뉴욕 12:00 — 당일 봉 진행 중
    private final AtomicInteger alpacaCalls = new AtomicInteger();
    private volatile Mode mode = Mode.BARS; // 가짜 서버 응답

    private enum Mode { BARS, EMPTY, RATE_LIMITED }

    private AnnotationConfigApplicationContext context;
    private MarketDataClient client;
    private MarketHolidayService service;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://data.test");
        MockRestServiceServer.bindTo(builder).build()
                .expect(ExpectedCount.manyTimes(), _ -> { }).andRespond(this::respond);
        // MarketDataClient 생성자가 package-private이라 컨테이너로 만든다
        context = new AnnotationConfigApplicationContext();
        context.registerBean(RestClient.class, builder::build);
        context.registerBean(AlpacaProperties.class, () -> new AlpacaProperties(null, "test-key", "test-secret", "https://data.test"));
        context.registerBean(Clock.class, () -> clock);
        context.register(MarketDataClient.class);
        context.refresh();
        client = context.getBean(MarketDataClient.class);
        service = new MarketHolidayService(mock(MarketCalendarPort.class), client, clock);
    }

    @AfterEach
    void tearDown() {
        context.close();
    }

    @Test
    void 기간_50개와_개수_30개를_바꿔_불러도_Alpaca는_종목과_조정_방식마다_한_번이다() {
        for (int i = 0; i < 50; i++) {
            service.getDailyCandles("SOXL", TODAY.minusYears(5).plusDays(i), TODAY.minusDays(i));
        }
        for (int count = 1; count <= 600; count += 20) {
            service.getDailyCandles("SOXL", count);
        }
        assertThat(alpacaCalls).hasValue(2); // 기간=원시가, 개수=분할 조정가

        service.getDailyCandles("QQQ", 600);
        assertThat(alpacaCalls).hasValue(3);
    }

    @Test
    void 동시에_불러도_Alpaca는_한_번이다() throws Exception {
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Callable<Integer>> calls = new ArrayList<>();
            for (int i = 1; i <= 50; i++) {
                int count = i;
                calls.add(() -> service.getDailyCandles("SOXL", count).size());
            }
            for (Future<Integer> result : executor.invokeAll(calls)) {
                assertThat(result.get()).isPositive();
            }
        }
        assertThat(alpacaCalls).hasValue(1);
    }

    @Test
    void 잘라_준_결과가_Alpaca를_직접_조회한_결과와_같다() {
        for (int count : new int[]{1, 2, 200, 599, 600}) {
            assertThat(service.getDailyCandles("SOXL", count))
                    .hasSize(count)
                    .isEqualTo(client.dailyCandles("SOXL", DailyCandleQuery.latest(count, Adjustment.SPLIT)));
        }
        // 기간 조회는 원시가 — 5년 경계, 주말로 시작·끝나는 기간, 하루, 오늘(진행 중인 봉), 미래 종료일
        List<LocalDate[]> ranges = List.of(
                new LocalDate[]{TODAY.minusYears(5), TODAY},
                new LocalDate[]{LocalDate.of(2025, 1, 4), LocalDate.of(2025, 2, 2)},
                new LocalDate[]{LocalDate.of(2025, 3, 3), LocalDate.of(2025, 3, 3)},
                new LocalDate[]{TODAY, TODAY},
                new LocalDate[]{TODAY.minusDays(10), TODAY.plusDays(1)},
                new LocalDate[]{TODAY.plusDays(1), TODAY.plusDays(2)});
        for (LocalDate[] range : ranges) {
            assertThat(service.getDailyCandles("SOXL", range[0], range[1]))
                    .isEqualTo(client.dailyCandles("SOXL", DailyCandleQuery.range(range[0], range[1], Adjustment.RAW)));
        }
    }

    // 관리자 매매표 차트는 from을 "마지막 발표일 − 5년 + 1일"로 보낸다 — 연휴로 발표일이 며칠 전이어도 받아야 한다
    @Test
    void 종료일이_며칠_전인_5년_기간도_받고_창보다_이른_시작일만_거절한다() {
        LocalDate to = TODAY.minusDays(7);

        assertThat(service.getDailyCandles("SOXL", to.minusYears(5), to)).isNotEmpty();
        assertThatThrownBy(() -> service.getDailyCandles("SOXL", TODAY.minusYears(6), TODAY.minusYears(5)))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("조회 시작일은 최근 5년 이내여야 합니다.");
    }

    @Test
    void 허용_목록_밖_종목은_Alpaca를_부르지_않고_거절한다() {
        for (String symbol : new String[]{"AAPL", "BRK.B", "SOXL,TQQQ", "soxl", ""}) {
            assertThatThrownBy(() -> service.getDailyCandles(symbol, 200))
                    .isInstanceOf(IllegalArgumentException.class).hasMessage("지원하지 않는 종목입니다.");
            assertThatThrownBy(() -> service.getDailyCandles(symbol, TODAY.minusDays(5), TODAY))
                    .isInstanceOf(IllegalArgumentException.class);
        }
        assertThat(alpacaCalls).hasValue(0);
    }

    // 전략·벤치마크 종목을 추가하면 캔들 허용 목록에도 들어 있어야 한다
    @Test
    void 전략_종목과_벤치마크_ETF와_대시보드_차트_종목은_모두_허용한다() {
        for (StrategyTicker ticker : StrategyTicker.values()) {
            assertThat(service.getDailyCandles(ticker.name(), 1)).hasSize(1);
        }
        for (EtfBenchmarkSymbol symbol : EtfBenchmarkSymbol.values()) {
            assertThat(service.getDailyCandles(symbol.name(), 1)).hasSize(1);
        }
        // kista-ui screens/dashboard/marketChartCategories.ts
        for (String symbol : List.of("QQQ", "SOXX", "SPY", "DIA", "IBIT", "ETHA", "GLD", "USO", "VIXY", "UUP", "IEF", "HYG")) {
            assertThat(service.getDailyCandles(symbol, 1)).hasSize(1);
        }
    }

    @Test
    void 정상_결과는_1시간_빈_결과는_10분_뒤에_다시_조회한다() {
        service.getDailyCandles("SOXL", 200);
        clock.advance(Duration.ofMinutes(59));
        service.getDailyCandles("SOXL", 200);
        assertThat(alpacaCalls).hasValue(1);
        clock.advance(Duration.ofMinutes(1));
        service.getDailyCandles("SOXL", 200);
        assertThat(alpacaCalls).hasValue(2);

        mode = Mode.EMPTY;
        assertThat(service.getDailyCandles("QQQ", 200)).isEmpty();
        clock.advance(Duration.ofMinutes(9));
        assertThat(service.getDailyCandles("QQQ", 100)).isEmpty();
        assertThat(alpacaCalls).hasValue(3);
        clock.advance(Duration.ofMinutes(1));
        mode = Mode.BARS;
        assertThat(service.getDailyCandles("QQQ", 200)).hasSize(200);
        assertThat(alpacaCalls).hasValue(4);
    }

    // 배치가 같은 Alpaca 키를 쓴다 — 한도에 걸린 동안 공개 요청이 호출을 보태지 않게 한다
    @Test
    void 조회가_실패하면_1분_동안_다시_부르지_않고_첫_실패만_보고_대상_예외로_올린다() {
        mode = Mode.RATE_LIMITED;
        assertThatThrownBy(() -> service.getDailyCandles("SOXL", 200)).isInstanceOf(MarketDataApiException.class);
        assertThatThrownBy(() -> service.getDailyCandles("SOXL", 100)).isInstanceOf(CandleUnavailableException.class);
        assertThat(alpacaCalls).hasValue(1);

        clock.advance(Duration.ofMinutes(1));
        mode = Mode.BARS;
        assertThat(service.getDailyCandles("SOXL", 200)).hasSize(200);
        assertThat(alpacaCalls).hasValue(2);
    }

    // start·end·sort·limit을 지키는 가짜 Alpaca — 평일마다 봉이 하나 있고, 거래량으로 조정 방식을 구분한다(raw 10, split 30, all 50)
    private ClientHttpResponse respond(ClientHttpRequest request) throws IOException {
        alpacaCalls.incrementAndGet();
        if (mode == Mode.RATE_LIMITED) {
            return withStatus(HttpStatus.TOO_MANY_REQUESTS).createResponse(request);
        }
        var params = UriComponentsBuilder.fromUri(request.getURI()).build().getQueryParams();
        String symbol = params.getFirst("symbols");
        LocalDate start = LocalDate.parse(Objects.requireNonNull(params.getFirst("start")));
        LocalDate end = params.getFirst("end") != null ? LocalDate.parse(Objects.requireNonNull(params.getFirst("end"))) : TODAY;
        List<LocalDate> days = start.isAfter(end) ? List.of() : start.datesUntil(end.plusDays(1))
                .filter(day -> day.getDayOfWeek() != DayOfWeek.SATURDAY && day.getDayOfWeek() != DayOfWeek.SUNDAY).toList();
        if ("desc".equals(params.getFirst("sort"))) {
            days = days.reversed();
        }
        String bars = mode == Mode.EMPTY ? "" : days.stream()
                .limit(Long.parseLong(Objects.requireNonNull(params.getFirst("limit"))))
                .map(day -> """
                        {"t":"%s","o":1,"h":2,"l":1,"c":%d,"v":%d}""".formatted(day.atStartOfDay(TimeZones.NY).toInstant(), day.toEpochDay(),
                        Map.of("raw", 10, "split", 30, "all", 50).get(params.getFirst("adjustment"))))
                .collect(Collectors.joining(","));
        return withSuccess("{\"bars\":{\"" + symbol + "\":[" + bars + "]},\"next_page_token\":null}", MediaType.APPLICATION_JSON).createResponse(request);
    }

    // 캐시 만료를 시험하려고 앞으로 돌릴 수 있는 시계
    private static final class MutableClock extends Clock {
        private volatile Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return TimeZones.KST;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return Clock.fixed(now, zone);
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
