package com.kista.tradingcore.broker.adapter.out.marketdata;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.platform.time.DailyBarSettlement;
import com.kista.shared.platform.time.TimeZones;
import com.kista.shared.platform.alpaca.AlpacaProperties;
import com.kista.shared.platform.cache.TtlResultCache;
import com.kista.tradingcore.broker.domain.model.BrokerCandle;
import com.kista.tradingcore.broker.domain.model.CorporateSplit;
import com.kista.tradingcore.broker.domain.model.DailyCandleQuery;
import com.kista.tradingcore.broker.domain.model.MarketDataApiException;
import com.kista.tradingcore.broker.domain.model.SplitProbe;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.modulith.NamedInterface;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.util.UriBuilder;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import java.util.stream.Stream;

// 계좌와 무관한 공용 시세(Alpaca) — 화면의 현재가와 확정된 값(전일 종가·확정 일봉·일봉 이력)의 단일 출처다.
// 주문 경로의 현재가는 여기가 아니라 계좌 증권사에서 읽는다(decisions.md "공용 시세는 Alpaca").
// 구현이 하나라 포트 인터페이스 없이 이 클래스를 직접 주입한다(가드 interfaces_must_earn_their_keep). 시그니처는 도메인 타입만 쓴다.
// 계약: 값이 없는 종목은 결과 맵에 키가 없다. 다른 출처·현재가로 대체하지 않는다. 날짜 인자는 미국 세션일이고 변환은 호출하는 쪽이 한다
@Slf4j
@Component
@NamedInterface("api")
public class MarketDataClient {

    private static final Duration LATEST_PRICE_TTL = Duration.ofSeconds(60); // 현재가 캐시
    private static final Duration SESSION_VALUE_TTL = Duration.ofHours(24);  // 세션일이 키에 든 확정 값 — 그날 내내
    private static final Duration CANDLES_TTL = Duration.ofHours(1);         // 일봉 이력 캐시
    private static final int PREV_CLOSE_LOOKBACK_DAYS = 10;                  // 전일 종가를 찾는 달력일 범위(연휴 포함)
    private static final int PAGE_LIMIT = 10_000;                            // Alpaca bars 한 페이지 최대 건수(종목 합산)
    private static final int CORPORATE_ACTIONS_LIMIT = 1_000;                // Alpaca corporate-actions 한 페이지 최대 건수
    private static final int PROBE_SESSIONS = 10;                            // 분할 조정 검사에 쓰는 최근 확정 세션 수
    private static final int PROBE_LOOKBACK_DAYS = 25;                       // 그 세션 수가 연휴에도 차는 달력일 범위
    private static final int ADJUSTED_PRICE_SCALE = 4;                       // 보정한 가격 자릿수 — 지표용으로 센트보다 잘게 두고, 주문가는 쓰는 쪽이 센트로 맞춘다
    private static final Pattern SYMBOL_FORMAT = Pattern.compile("^[A-Z][A-Z0-9.]{0,9}$"); // 단일 종목 코드(콤마 등으로 다종목 조회 방지)
    private static final String FEED_IEX = "iex";                            // 실시간, 한 거래소
    private static final String FEED_DELAYED_SIP = "delayed_sip";            // 15분 지연 통합 시세(snapshot 전용)
    private static final String FEED_SIP = "sip";                            // 통합 시세 일봉

    private final RestClient marketDataAlpacaRestClient; // 시세 API baseUrl 고정
    private final AlpacaProperties alpacaProperties;     // 인증 헤더 값
    private final Clock clock;                           // 오늘 세션 판정·캐시 만료
    private final TtlResultCache cache;                  // 종목별 인메모리 캐시(시세를 읽는 프로세스는 하나)
    private final Map<String, PriceOverride> overrides = new ConcurrentHashMap<>(); // 종목 코드별 비율 보정 — 종목당 마지막 등록 하나만
    private final AtomicLong overrideVersion = new AtomicLong();                    // 보정 등록·해제 순번 — 캐시 키에 들어가 옛 조회 결과를 가른다

    MarketDataClient(RestClient marketDataAlpacaRestClient, AlpacaProperties alpacaProperties, Clock clock) {
        this.marketDataAlpacaRestClient = marketDataAlpacaRestClient;
        this.alpacaProperties = alpacaProperties;
        this.clock = clock;
        this.cache = new TtlResultCache(clock);
    }

    // 근사 현재가 — iex와 지연 통합 시세 중 체결 시각이 더 늦은 쪽. 화면·Mock 계좌용
    public Map<StrategyTicker, BigDecimal> latestPrices(Collection<StrategyTicker> tickers) {
        return cachedPerTicker("latest", "", tickers, LATEST_PRICE_TTL, (missing, applied) -> loadLatestPrices(missing));
    }

    // usSessionDate 세션의 확정 일봉(원주가 OHLC). 마감+16분 전에는 진행 중인 봉이 오므로 호출하는 쪽이 마감 뒤에 부른다
    public Map<StrategyTicker, BrokerCandle> confirmedBars(Collection<StrategyTicker> tickers, LocalDate usSessionDate) {
        // 완결 전에 읽은 봉이 그날 내내 남지 않게, 정규 마감 16:00 + 통합 시세 지연 15분이 지난 뒤에 읽은 값만 캐시한다
        // ponytail: 조기 마감일(13:00)은 16:16까지 캐시만 안 된다. 완결 전 호출을 거부하려면 세션 closeAt을 인자로 받는다(N19)
        boolean settled = DailyBarSettlement.isSettled(usSessionDate, clock.instant());
        return cachedPerTicker("bar", usSessionDate, tickers, settled ? SESSION_VALUE_TTL : Duration.ZERO, (missing, applied) -> {
            // 최근 세션에 end를 주면 무료 키는 403이다 — end 없이 받아 봉 날짜로 고른다
            Map<String, List<Bar>> bars = fetchBars(symbols(missing), usSessionDate, null, DailyCandleQuery.Adjustment.RAW, false, null, applied);
            return pickPerTicker(missing, bars, list -> list.stream()
                    .filter(bar -> bar.date().equals(usSessionDate)).findFirst().filter(Bar::hasClose).map(Bar::toCandle).orElse(null));
        });
    }

    // usSessionDate 세션 직전 확정 종가(분할 조정). 뉴욕 정산(16:16) 전에는 뉴욕 오늘 봉이 진행 중이라 고르지 않는다
    public Map<StrategyTicker, BigDecimal> closesBefore(Collection<StrategyTicker> tickers, LocalDate usSessionDate) {
        Instant now = clock.instant();
        LocalDate nyToday = LocalDate.ofInstant(now, TimeZones.NY);
        Instant todaySettledAt = DailyBarSettlement.settledAt(nyToday); // 뉴욕 오늘 봉 정산 시각
        // 뉴욕 오늘 봉이 아직 완결 전인지(오늘 16:16 이전)
        boolean todayUnsettled = now.isBefore(todaySettledAt);
        // 정산 전에 세션일이 뉴욕 오늘 뒤면 결과는 정산 시각 전엔 바뀌지 않으므로 그 시각까지만 캐시한다
        // ponytail: 만료는 저장 시각 기준이라 조회 지연(수 초)만큼 16:16을 넘길 수 있다 — 화면·등록 경로만 해당, 배치는 세션일=뉴욕 오늘이라 이 분기를 안 탄다
        Duration ttl = todayUnsettled && usSessionDate.isAfter(nyToday) ? Duration.between(now, todaySettledAt) : SESSION_VALUE_TTL;
        return cachedPerTicker("prevClose", usSessionDate, tickers, ttl, (missing, applied) -> {
            Map<String, List<Bar>> bars = fetchBars(symbols(missing), usSessionDate.minusDays(PREV_CLOSE_LOOKBACK_DAYS), null,
                    DailyCandleQuery.Adjustment.SPLIT, false, null, applied);
            // 응답에 세션일 봉(진행 중)이 섞여 와도 세션일보다 앞인 마지막 봉만 쓰고, 정산 전 뉴욕 오늘 봉도 뺀다
            return pickPerTicker(missing, bars, list -> list.stream()
                    .filter(bar -> bar.date().isBefore(usSessionDate))
                    .filter(bar -> !(todayUnsettled && bar.date().equals(nyToday)))
                    .max(Comparator.comparing(Bar::date)).filter(Bar::hasClose).map(Bar::c).orElse(null));
        });
    }

    // usDate 하루의 종가(분할 조정) — 그날 봉이 없으면 키가 없다. 배치 전일종가가 직전 세션 봉 누락 때 더 오래된 봉을 조용히 쓰지 않게 한다
    public Map<StrategyTicker, BigDecimal> closesOn(Collection<StrategyTicker> tickers, LocalDate usDate) {
        boolean settled = DailyBarSettlement.isSettled(usDate, clock.instant());
        return cachedPerTicker("closeOn", usDate, tickers, settled ? SESSION_VALUE_TTL : Duration.ZERO, (missing, applied) -> {
            Map<String, List<Bar>> bars = fetchBars(symbols(missing), usDate, null, DailyCandleQuery.Adjustment.SPLIT, false, null, applied);
            return pickPerTicker(missing, bars, list -> list.stream()
                    .filter(bar -> bar.date().equals(usDate)).findFirst().filter(Bar::hasClose).map(Bar::c).orElse(null));
        });
    }

    // 지금 기준 마지막 확정 종가 — 배치 밖 호출부(등록·미리보기·이력·통계)의 공용 규칙
    public Map<StrategyTicker, BigDecimal> latestCloses(Collection<StrategyTicker> tickers) {
        return closesBefore(tickers, LocalDate.now(clock.withZone(TimeZones.NY)).plusDays(1));
    }

    // latestCloses의 단건 — 없으면 대체값 없이 예외
    public BigDecimal requireLatestClose(StrategyTicker ticker) {
        return requireClose(ticker, latestCloses(List.of(ticker)).get(ticker));
    }

    // usSessionDate 세션의 확정 종가 — 없으면 예외
    public BigDecimal requireConfirmedClose(StrategyTicker ticker, LocalDate usSessionDate) {
        BrokerCandle bar = confirmedBars(List.of(ticker), usSessionDate).get(ticker);
        return requireClose(ticker, bar != null ? bar.close() : null);
    }

    // usSessionDate 하루의 분할 조정 종가 — 없으면 예외
    public BigDecimal requireSplitAdjustedClose(StrategyTicker ticker, LocalDate usSessionDate) {
        return requireClose(ticker, closesOn(List.of(ticker), usSessionDate).get(ticker));
    }

    private static BigDecimal requireClose(StrategyTicker ticker, @Nullable BigDecimal close) {
        if (close == null) {
            throw new IllegalStateException(ticker.name() + " 종가를 조회하지 못했습니다.");
        }
        return close;
    }

    // 분할·병합 공시 — 조회 실패나 깨진 항목은 "없음"으로 돌려주지 않고 예외다
    public List<CorporateSplit> corporateSplits(Collection<StrategyTicker> tickers, LocalDate from, LocalDate to) {
        if (tickers.isEmpty()) return List.of();
        Map<String, StrategyTicker> bySymbol = new HashMap<>();
        tickers.forEach(ticker -> bySymbol.put(ticker.name(), ticker));
        return fetchSplitActions(symbols(tickers), from, to).stream()
                .filter(action -> bySymbol.containsKey(action.symbol()))
                .map(action -> action.toCorporateSplit(bySymbol.get(action.symbol()))).toList();
    }

    // usSessionDate 직전 확정 10개 세션의 RAW·SPLIT 종가 — 공급자가 분할을 조정했는지 보는 값이라 비율 보정을 걸지 않고 캐시를 읽지도 쓰지도 않는다
    public Map<StrategyTicker, SplitProbe> probeSplits(Collection<StrategyTicker> tickers, LocalDate usSessionDate) {
        if (tickers.isEmpty()) return Map.of();
        LocalDate lastDate = DailyBarSettlement.clampToSettled(usSessionDate.minusDays(1), clock.instant()); // 진행 중인 봉 제외
        LocalDate start = usSessionDate.minusDays(PROBE_LOOKBACK_DAYS);
        String symbols = symbols(tickers);
        Map<String, List<Bar>> raw = fetchRawBars(symbols, start, null, DailyCandleQuery.Adjustment.RAW, false, null);
        Map<String, List<Bar>> split = fetchRawBars(symbols, start, null, DailyCandleQuery.Adjustment.SPLIT, false, null);
        Map<StrategyTicker, SplitProbe> result = new EnumMap<>(StrategyTicker.class);
        for (StrategyTicker ticker : tickers) {
            NavigableMap<LocalDate, BigDecimal> rawCloses = recentCloses(raw.get(ticker.name()), lastDate);
            NavigableMap<LocalDate, BigDecimal> splitCloses = recentCloses(split.get(ticker.name()), lastDate);
            // 한쪽이라도 없으면 비교할 수 없다 — 값 없음(키 없음)
            if (!rawCloses.isEmpty() && !splitCloses.isEmpty()) {
                result.put(ticker, new SplitProbe(rawCloses, splitCloses));
            }
        }
        return result;
    }

    // lastDate까지의 최근 10개 종가
    private static NavigableMap<LocalDate, BigDecimal> recentCloses(@Nullable List<Bar> bars, LocalDate lastDate) {
        NavigableMap<LocalDate, BigDecimal> closes = new TreeMap<>();
        if (bars == null) return closes;
        bars.stream().filter(bar -> !bar.date().isAfter(lastDate)).filter(Bar::hasClose)
                .sorted(Comparator.comparing(Bar::date).reversed()).limit(PROBE_SESSIONS)
                .forEach(bar -> closes.put(bar.date(), bar.c()));
        return closes;
    }

    // 공급자가 분할을 아직 조정하지 않은 종목의 SPLIT·ALL 봉을 exDate 전까지 priceDivisor로 나눠 읽게 한다. 둘 다 null이면 해제.
    // 부를 때마다 그 종목의 캐시를 비운다
    public void overrideUnadjusted(StrategyTicker ticker, @Nullable LocalDate exDate, @Nullable BigDecimal priceDivisor) {
        if ((exDate == null) != (priceDivisor == null) || (priceDivisor != null && priceDivisor.signum() <= 0)) {
            throw new IllegalArgumentException("시세 보정은 분할일과 0보다 큰 나누는 값을 함께 지정해야 합니다.");
        }
        // 순번이 매번 달라 진행 중이던 조회는 옛 키에 저장된다 — 비운 뒤에 옛 값이 새 키로 들어오지 않는다
        overrides.put(ticker.name(), new PriceOverride(overrideVersion.incrementAndGet(), exDate, priceDivisor));
        cache.invalidateIf(key -> key instanceof CacheKey k && k.symbol().equals(ticker.name()));
    }

    // 일봉 이력(오름차순) — 차트·DCA 지표·백테스트. symbol은 전략 종목이 아닌 것(지수 ETF)도 받는다
    public List<BrokerCandle> dailyCandles(String symbol, DailyCandleQuery query) {
        // 다종목 symbols= 주입 차단 — 캐시·HTTP 전에 거절
        if (symbol == null || !SYMBOL_FORMAT.matcher(symbol).matches()) throw new IllegalArgumentException("종목 코드 형식이 올바르지 않습니다.");
        Map<String, PriceOverride> applied = Map.copyOf(overrides); // 키와 조회가 같은 보정을 쓰게 한 번만 읽는다
        List<BrokerCandle> cached = cache.getOrCompute(new CacheKey("candles", query, symbol, applied.get(symbol)), CANDLES_TTL, () -> {
            List<BrokerCandle> loaded = loadDailyCandles(symbol, query, applied);
            return loaded.isEmpty() ? null : loaded; // 빈 결과는 캐시하지 않는다
        });
        return cached != null ? cached : List.of();
    }

    private Map<StrategyTicker, BigDecimal> loadLatestPrices(List<StrategyTicker> tickers) {
        String symbols = symbols(tickers);
        MarketDataApiException failure = null;
        Map<String, Trade> latest = new HashMap<>();
        for (String feed : List.of(FEED_IEX, FEED_DELAYED_SIP)) {
            try {
                fetchSnapshots(symbols, feed).forEach((symbol, snapshot) -> {
                    if (snapshot != null && snapshot.latestTrade() != null && snapshot.latestTrade().t() != null && snapshot.latestTrade().p() != null) {
                        // 거래가 적은 종목은 iex 최근 체결이 며칠 전일 수 있다 — 더 늦은 체결을 고른다
                        latest.merge(symbol, snapshot.latestTrade(), (a, b) -> b.at().isAfter(a.at()) ? b : a);
                    }
                });
            } catch (MarketDataApiException e) {
                // 한쪽 피드 실패는 다른 쪽만으로 답한다 — 거래 적은 종목의 값이 묵을 수 있어 경고로 남긴다
                log.warn("[시세] Alpaca 현재가 피드 {} 실패, 남은 피드로 답합니다: {}", feed, e.getMessage());
                if (failure != null) {
                    e.addSuppressed(failure);
                }
                failure = e;
            }
        }
        if (latest.isEmpty() && failure != null) {
            throw failure;
        }
        return pickPerTicker(tickers, latest, Trade::p);
    }

    private List<BrokerCandle> loadDailyCandles(String symbol, DailyCandleQuery query, Map<String, PriceOverride> applied) {
        LocalDate today = LocalDate.now(clock.withZone(TimeZones.NY));
        // 오늘 이후가 끝이면 end를 뺀다(최근 15분에 걸리면 403)
        LocalDate end = query.to() != null && query.to().isBefore(today) ? query.to() : null;
        if (query.count() == null) {
            return fetchBars(symbol, query.from(), end, query.adjustment(), false, null, applied).getOrDefault(symbol, List.of()).stream()
                    .filter(bar -> query.to() == null || !bar.date().isAfter(query.to()))
                    .filter(Bar::hasClose)
                    .map(Bar::toCandle).toList();
        }
        // 최근 N개: 내림차순으로 N개만 받아 뒤집는다. 시작일은 거래일이 달력일의 절반을 넘는다는 여유로 잡는다
        LocalDate start = (end != null ? end : today).minusDays(query.count() * 2L + 30);
        // to 지정(확정 봉 계약)인데 end를 뺀 경우 응답에 진행 중인 오늘 봉이 섞일 수 있다 — 마감+16분 전이면 버리고, 한 개 빠져도 count개가 차도록 limit을 하나 더 받는다
        boolean dropOpenBar = query.to() != null && end == null
                && !DailyBarSettlement.isSettled(today, clock.instant());
        return fetchBars(symbol, start, end, query.adjustment(), true, query.count() + (dropOpenBar ? 1 : 0), applied).getOrDefault(symbol, List.of()).stream()
                .filter(bar -> query.to() == null || !bar.date().isAfter(query.to()))
                .filter(bar -> !dropOpenBar || !bar.date().equals(today))
                .filter(Bar::hasClose)
                .limit(query.count())
                .sorted(Comparator.comparing(Bar::date))
                .map(Bar::toCandle).toList();
    }

    // GET /v2/stocks/snapshots — 응답은 종목을 키로 한 맵
    private Map<String, Snapshot> fetchSnapshots(String symbols, String feed) {
        Map<String, Snapshot> body = get(new ParameterizedTypeReference<>() {},
                uri -> uri.path("/v2/stocks/snapshots").queryParam("symbols", symbols).queryParam("feed", feed).build());
        return body != null ? body : Map.of();
    }

    // GET /v1/corporate-actions — 응답은 종류별 배열이고 해당 종류가 없으면 배열이 빠진다. next_page_token이 없을 때까지 따라간다.
    // 일부만 받은 결과를 전부인 것처럼 돌려주지 않는다 — 본문·종목이 비거나 페이지 토큰이 되풀이되면 예외
    private List<SplitAction> fetchSplitActions(String symbols, LocalDate from, LocalDate to) {
        List<SplitAction> result = new ArrayList<>();
        Set<String> seenTokens = new HashSet<>(); // 이미 받은 페이지 토큰
        String pageToken = null;
        do {
            String token = pageToken;
            CorporateActionsResponse page = get(new ParameterizedTypeReference<>() {}, uri -> buildPage(uri.path("/v1/corporate-actions")
                    .queryParam("symbols", symbols)
                    .queryParam("types", "forward_split,reverse_split")
                    .queryParam("start", from)
                    .queryParam("end", to)
                    .queryParam("limit", CORPORATE_ACTIONS_LIMIT), token));
            if (page == null || page.actions() == null) {
                throw new MarketDataApiException("분할 공시 응답이 비어 있습니다.", null);
            }
            Stream.of(page.actions().forwardSplits(), page.actions().reverseSplits())
                    .filter(Objects::nonNull).forEach(result::addAll);
            pageToken = page.nextPageToken();
            if (pageToken != null && !seenTokens.add(pageToken)) {
                throw new MarketDataApiException("분할 공시 페이지가 되풀이됩니다.", null);
            }
        } while (pageToken != null);
        if (result.stream().anyMatch(action -> action == null || action.symbol() == null)) {
            throw new MarketDataApiException("분할 공시에 종목이 없는 항목이 있습니다.", null);
        }
        return result;
    }

    // 공급자 봉에 등록된 비율 보정을 적용한다 — SPLIT·ALL의 분할일 전 봉만, RAW는 그대로
    private Map<String, List<Bar>> fetchBars(String symbols, LocalDate start, @Nullable LocalDate end, DailyCandleQuery.Adjustment adjustment,
                                             boolean descending, @Nullable Integer maxBars, Map<String, PriceOverride> applied) {
        Map<String, List<Bar>> bars = fetchRawBars(symbols, start, end, adjustment, descending, maxBars);
        if (adjustment != DailyCandleQuery.Adjustment.RAW) {
            bars.replaceAll((symbol, list) -> {
                PriceOverride override = applied.get(symbol);
                return override == null ? list : list.stream().map(override::adjust).toList();
            });
        }
        return bars;
    }

    // 공급자가 준 그대로의 봉. GET /v2/stocks/bars — limit은 종목 합산이고 종목순·시각순으로 온다. next_page_token이 없을 때까지(또는 maxBars를 채울 때까지) 따라간다
    private Map<String, List<Bar>> fetchRawBars(String symbols, LocalDate start, @Nullable LocalDate end,
                                                DailyCandleQuery.Adjustment adjustment, boolean descending, @Nullable Integer maxBars) {
        Map<String, List<Bar>> result = new HashMap<>();
        int total = 0;
        String pageToken = null;
        do {
            String token = pageToken;
            BarsResponse page = get(new ParameterizedTypeReference<>() {}, uri -> {
                uri.path("/v2/stocks/bars")
                        .queryParam("symbols", symbols)
                        .queryParam("timeframe", "1Day")
                        .queryParam("feed", FEED_SIP) // iex 일봉 종가는 통합 종가와 다르다
                        .queryParam("adjustment", adjustment.name().toLowerCase(Locale.ROOT))
                        .queryParam("start", start)
                        .queryParam("sort", descending ? "desc" : "asc")
                        .queryParam("limit", maxBars != null ? Math.min(maxBars, PAGE_LIMIT) : PAGE_LIMIT);
                if (end != null) {
                    uri.queryParam("end", end);
                }
                return buildPage(uri, token);
            });
            if (page == null || page.bars() == null) {
                break;
            }
            for (Map.Entry<String, List<Bar>> entry : page.bars().entrySet()) {
                result.computeIfAbsent(entry.getKey(), key -> new ArrayList<>()).addAll(entry.getValue());
                total += entry.getValue().size();
            }
            // 같은 토큰이 되돌아오면 끝없이 돌지 않게 멈춘다
            pageToken = page.nextPageToken() != null && !page.nextPageToken().equals(token) ? page.nextPageToken() : null;
        } while (pageToken != null && (maxBars == null || total < maxBars));
        return result;
    }

    // 토큰은 URI 변수로 넘겨 '+' 같은 문자까지 인코딩한다
    private static URI buildPage(UriBuilder uri, @Nullable String token) {
        return token == null ? uri.build() : uri.queryParam("page_token", "{token}").build(token);
    }

    // 인증 헤더를 붙인 GET — 본문이 없으면 null
    private <T> @Nullable T get(ParameterizedTypeReference<T> type, Function<UriBuilder, URI> uri) {
        return withOneRetry(() -> marketDataAlpacaRestClient.get()
                .uri(uri)
                .header("APCA-API-KEY-ID", alpacaProperties.apiKey())
                .header("APCA-API-SECRET-KEY", alpacaProperties.apiSecret())
                .retrieve()
                .body(type));
    }

    // 연결 실패·5xx만 한 번 다시 부른다 — 4xx(권한·인자)는 다시 불러도 같다. 끝내 실패하면 503 매핑 타입으로 바꿔 던진다(원인 보존)
    private static <T> T withOneRetry(Supplier<T> call) {
        try {
            try {
                return call.get();
            } catch (ResourceAccessException | HttpServerErrorException e) {
                return call.get();
            }
        } catch (RestClientException e) {
            throw new MarketDataApiException("시세 조회에 실패했습니다.", e);
        }
    }

    // 캐시에 있는 종목은 그대로, 없는 종목만 한 번에 조회한다. null(값 없음·실패)은 저장하지 않는다
    // 보정은 시작할 때 한 번만 읽어 키와 loader가 같은 값을 쓴다 — 조회 중에 바뀌면 결과는 옛 키에 남아 다시 읽히지 않는다
    private <V> Map<StrategyTicker, V> cachedPerTicker(String kind, Object scope, Collection<StrategyTicker> tickers, Duration ttl,
                                                       BiFunction<List<StrategyTicker>, Map<String, PriceOverride>, Map<StrategyTicker, V>> loader) {
        Map<String, PriceOverride> applied = Map.copyOf(overrides);
        Map<StrategyTicker, V> result = new EnumMap<>(StrategyTicker.class);
        List<StrategyTicker> missing = new ArrayList<>();
        for (StrategyTicker ticker : tickers.stream().distinct().toList()) {
            V hit = cache.peek(new CacheKey(kind, scope, ticker.name(), applied.get(ticker.name())));
            if (hit != null) {
                result.put(ticker, hit);
            } else {
                missing.add(ticker);
            }
        }
        if (!missing.isEmpty()) {
            loader.apply(missing, applied).forEach((ticker, value) ->
                    result.put(ticker, cache.getOrCompute(new CacheKey(kind, scope, ticker.name(), applied.get(ticker.name())), ttl, () -> value)));
        }
        return result;
    }

    private static <S, V> Map<StrategyTicker, V> pickPerTicker(List<StrategyTicker> tickers, Map<String, S> bySymbol, Function<S, V> pick) {
        Map<StrategyTicker, V> result = new EnumMap<>(StrategyTicker.class);
        for (StrategyTicker ticker : tickers) {
            S source = bySymbol.get(ticker.name());
            V value = source != null ? pick.apply(source) : null;
            if (value != null) {
                result.put(ticker, value);
            }
        }
        return result;
    }

    private static String symbols(Collection<StrategyTicker> tickers) {
        return String.join(",", tickers.stream().map(StrategyTicker::name).toList());
    }

    // override: 조회할 때의 보정(없으면 null) — 등록·해제마다 순번이 달라 키도 달라진다
    private record CacheKey(String kind, Object scope, String symbol, @Nullable PriceOverride override) {}

    // 비율 보정 한 건 — exDate·divisor가 null이면 해제된 상태
    private record PriceOverride(long version, @Nullable LocalDate exDate, @Nullable BigDecimal divisor) {
        Bar adjust(Bar bar) {
            if (exDate == null || !bar.date().isBefore(exDate)) return bar;
            return new Bar(bar.t(), divide(bar.o()), divide(bar.h()), divide(bar.l()), divide(bar.c()), bar.v());
        }

        private @Nullable BigDecimal divide(@Nullable BigDecimal price) {
            return price == null ? null : price.divide(divisor, ADJUSTED_PRICE_SCALE, RoundingMode.HALF_UP);
        }
    }

    record Trade(String t, BigDecimal p) {
        Instant at() {
            return Instant.parse(t); // RFC-3339 나노초
        }
    }

    record Snapshot(Trade latestTrade) {}

    record Bar(String t, BigDecimal o, BigDecimal h, BigDecimal l, BigDecimal c, long v) {
        // 일봉 시각은 뉴욕 자정이다 — 미국 세션일로 읽는다
        LocalDate date() {
            return Instant.parse(t).atZone(TimeZones.NY).toLocalDate();
        }

        // 종가가 없거나 0 이하인 봉은 값 없음으로 본다 — 0원이 전일종가·확정 종가로 계산에 들어가지 않게.
        // 봉을 고른 뒤에 판정한다(먼저 버리면 더 오래된 봉이 전일종가로 조용히 쓰인다)
        boolean hasClose() {
            if (c != null && c.signum() > 0) return true;
            log.warn("[시세] 종가 없는 봉 무시 — 시각 {}, 종가 {}", t, c);
            return false;
        }

        BrokerCandle toCandle() {
            return new BrokerCandle(date(), o, h, l, c, v);
        }
    }

    record BarsResponse(Map<String, List<Bar>> bars, @JsonProperty("next_page_token") String nextPageToken) {}

    record SplitAction(String id, String symbol, @JsonProperty("ex_date") LocalDate exDate,
                       @JsonProperty("old_rate") BigDecimal oldRate, @JsonProperty("new_rate") BigDecimal newRate) {
        // 필수 값이 빠졌거나 비율이 양수가 아니면 예외 — 분할을 조용히 놓치지 않는다
        CorporateSplit toCorporateSplit(StrategyTicker ticker) {
            if (id == null || exDate == null || oldRate == null || oldRate.signum() <= 0 || newRate == null || newRate.signum() <= 0) {
                throw new MarketDataApiException(ticker.name() + " 분할 공시 형식이 올바르지 않습니다.", null);
            }
            return new CorporateSplit(id, ticker, exDate, oldRate, newRate);
        }
    }

    record CorporateActions(@JsonProperty("forward_splits") @Nullable List<SplitAction> forwardSplits,
                            @JsonProperty("reverse_splits") @Nullable List<SplitAction> reverseSplits) {}

    record CorporateActionsResponse(@JsonProperty("corporate_actions") @Nullable CorporateActions actions,
                                    @JsonProperty("next_page_token") @Nullable String nextPageToken) {}
}
