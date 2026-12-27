package com.kista.tradingcore.trading.application.service;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClientFixture;
import com.kista.tradingcore.broker.domain.model.DailyCandleQuery;
import com.kista.tradingcore.broker.domain.model.MarketDataApiException;
import com.kista.tradingcore.broker.domain.model.PriceSnapshot;
import com.kista.tradingcore.broker.domain.model.SplitProbe;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.privacy.application.port.output.PrivacyTradePort;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBase;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StockSplitStore;
import com.kista.tradingcore.trading.adapter.out.persistence.TradingBatchRunStore;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import com.kista.tradingcore.trading.application.event.TradingProblemEvent;
import com.kista.tradingcore.trading.application.service.support.TradingBatchGuard;
import com.kista.tradingcore.trading.domain.model.BatchContext;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.SplitRatio;
import com.kista.tradingcore.trading.domain.model.StockSplit;
import com.kista.tradingcore.trading.domain.model.StockSplitSource;
import com.kista.tradingcore.trading.domain.model.StockSplitStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static com.kista.shared.kernel.StrategyTicker.SOXL;
import static com.kista.shared.kernel.StrategyTicker.TQQQ;
import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static com.kista.tradingcore.support.TradingFixtures.tradingAccount;
import static com.kista.tradingcore.support.TradingFixtures.tradingUserProfile;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

// 분할일은 2026-11-16(월), 그 세션의 KST 거래일은 11-17. 기본 시각은 분할일 개장 전(뉴욕 08:30)이다
@Execution(ExecutionMode.SAME_THREAD) // SplitGuard 로거에 붙인 appender에 다른 테스트의 로그가 섞이지 않게 한다
class SplitGuardTest {

    private static final LocalDate EX_DATE = LocalDate.of(2026, 11, 16);
    private static final LocalDate NEXT_SESSION = LocalDate.of(2026, 11, 17); // 이번 세션 다음 날
    private static final LocalDate TRADE_DATE = LocalDate.of(2026, 11, 17);
    private static final Instant BEFORE_OPEN = Instant.parse("2026-11-16T13:30:00Z");
    private static final SplitRatio ONE_TO_TWO = new SplitRatio(BigDecimal.ONE, BigDecimal.TWO);

    private final StockSplitStore store = mock(StockSplitStore.class);
    private final CyclePositionStore positionStore = mock(CyclePositionStore.class);
    private final TradingBatchRunStore batchRunStore = mock(TradingBatchRunStore.class);
    private final MarketDataClient marketData = mock(MarketDataClient.class);
    private final MarketCalendarPort calendar = SplitTimesTest.calendar(Set.of(), Map.of());
    private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    private final PrivacyTradePort privacyTradePort = mock(PrivacyTradePort.class);
    private final SplitGuard guard = guardAt(BEFORE_OPEN, marketData);

    private final BatchContext tqqq = context(TQQQ);
    private final BatchContext soxl = context(SOXL);

    @BeforeEach
    void setUp() {
        // 시세는 기본으로 두 종목 모두 비율 1
        observe(Map.of(TQQQ, "1", SOXL, "1"));
        // 직전 세션(11-13)의 KST 거래일은 모두 리포트했다
        doReturn(true).when(batchRunStore).isReported(eq(LocalDate.of(2026, 11, 14)), any());
    }

    private SplitGuard guardAt(Instant now, MarketDataClient client) {
        return new SplitGuard(store, positionStore, batchRunStore, client, calendar, new SplitTimes(calendar), privacyTradePort, new TradingBatchGuard(publisher), publisher,
                Clock.fixed(now, TimeZones.KST));
    }

    private static BatchContext context(StrategyTicker ticker) {
        UUID userId = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        var strategy = aStrategy().accountId(accountId).ticker(ticker).build();
        return new BatchContext(strategy, aStrategyCycle().strategyId(strategy.id()).build(), tradingAccount(accountId, userId), tradingUserProfile(userId));
    }

    // 등록된 분할 — 저장소는 종목과 날짜로 거른다
    private void register(StockSplit... splits) {
        doAnswer(call -> {
            Collection<StrategyTicker> tickers = call.getArgument(0);
            LocalDate since = call.getArgument(1);
            return List.of(splits).stream().filter(s -> tickers.contains(s.ticker()) && !s.exDate().isBefore(since)).toList();
        }).when(store).findByTickersSince(any(), any());
    }

    private static StockSplit split(StrategyTicker ticker, LocalDate exDate, StockSplitStatus status) {
        return split(ticker, exDate, ONE_TO_TWO, status);
    }

    private static StockSplit split(StrategyTicker ticker, LocalDate exDate, SplitRatio ratio, StockSplitStatus status) {
        return new StockSplit(UUID.randomUUID(), ticker, exDate, ratio, StockSplitSource.CORPORATE_ACTION, null, status);
    }

    // 최근 10개 세션 모두 관측 비율(RAW÷SPLIT)이 같다
    private void observe(Map<StrategyTicker, String> ratios) {
        doAnswer(call -> {
            LocalDate session = call.getArgument(1);
            return ratios.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey, e -> probe(session, new BigDecimal(e.getValue()))));
        }).when(marketData).probeSplits(any(), any());
    }

    private static SplitProbe probe(LocalDate session, BigDecimal ratio) {
        NavigableMap<LocalDate, BigDecimal> raw = new TreeMap<>();
        NavigableMap<LocalDate, BigDecimal> split = new TreeMap<>();
        for (LocalDate date = session.minusDays(1); raw.size() < 10; date = date.minusDays(1)) {
            if (date.getDayOfWeek() == DayOfWeek.SATURDAY || date.getDayOfWeek() == DayOfWeek.SUNDAY) continue;
            raw.put(date, new BigDecimal("100").multiply(ratio));
            split.put(date, new BigDecimal("100"));
        }
        return new SplitProbe(raw, split);
    }

    private void pending(BatchContext... contexts) {
        doReturn(List.of(contexts).stream().map(ctx -> ctx.strategy().id()).collect(Collectors.toSet())).when(store).findPendingStrategyIds(any());
    }

    private List<BatchContext> exclude() {
        return guard.excludeBlocked(List.of(tqqq, soxl), TRADE_DATE, "개장 배치");
    }

    private List<Object> events() {
        ArgumentCaptor<Object> events = ArgumentCaptor.forClass(Object.class);
        verify(publisher, atLeastOnce()).publishEvent(events.capture());
        return events.getAllValues();
    }

    private List<String> adminAlerts() {
        return events().stream().filter(TradingErrorEvent.class::isInstance).map(e -> ((TradingErrorEvent) e).message()).toList();
    }

    private List<TradingProblemEvent> userAlerts() {
        return events().stream().filter(TradingProblemEvent.class::isInstance).map(TradingProblemEvent.class::cast).toList();
    }

    @Test
    void PENDING_전략만_빼고_관리자와_사용자에게_알린다() {
        StockSplit split = split(TQQQ, EX_DATE, StockSplitStatus.DETECTED);
        register(split);
        observe(Map.of(TQQQ, "2", SOXL, "1"));
        pending(tqqq);

        assertThat(exclude()).containsExactly(soxl);

        // 분할일 뉴욕 0시 전에 만든 전략이 대상이고, 만든 뒤에 읽는다
        var order = inOrder(store);
        order.verify(store).ensurePending(split, Instant.parse("2026-11-16T05:00:00Z"));
        order.verify(store).findPendingStrategyIds(any());
        assertThat(adminAlerts()).anyMatch(m -> m.contains("개장 배치") && m.contains("TQQQ") && !m.contains("SOXL"));
        assertThat(userAlerts()).singleElement().satisfies(e -> {
            assertThat(e.userId()).isEqualTo(tqqq.userProfile().userId());
            assertThat(e.toString()).contains("주식분할 반영 전이라 주문을 내지 않았습니다");
        });
    }

    @Test
    void 막을_것이_없으면_알리지_않고_보정도_건드리지_않는다() {
        assertThat(exclude()).containsExactly(tqqq, soxl);

        verifyNoInteractions(publisher);
        verify(marketData, never()).overrideUnadjusted(any(), any(), any()); // 최근 분할이 없으면 캐시를 비우지 않는다
    }

    @Test
    void 알림_발행이_실패해도_제외한다() {
        register(split(TQQQ, EX_DATE, StockSplitStatus.DETECTED));
        observe(Map.of(TQQQ, "2", SOXL, "1"));
        pending(tqqq);
        doThrow(new IllegalStateException("발행 실패")).when(publisher).publishEvent(any(Object.class));

        assertThat(exclude()).containsExactly(soxl);
    }

    @Test
    void 설명되지_않는_비율이면_분할을_만들고_그_배치에서_바로_뺀다() {
        // 99.99 ÷ 50.00 = 정확히 1.9998 — 센트 반올림이 섞인 값이라 비율로 저장하지 않는다
        observe(Map.of(TQQQ, "1.9998", SOXL, "1"));
        StockSplit created = split(TQQQ, EX_DATE, null, StockSplitStatus.DETECTED);
        doAnswer(call -> {
            register(created);
            return true;
        }).when(store).insertIfAbsent(any());

        assertThat(exclude()).containsExactly(soxl);

        verify(store).insertIfAbsent(new StockSplit(null, TQQQ, EX_DATE, null, StockSplitSource.PRICE_CHECK, null, StockSplitStatus.DETECTED));
        verify(store).ensurePending(created, Instant.parse("2026-11-16T05:00:00Z"));
        verify(marketData).overrideUnadjusted(TQQQ, null, null); // 비율 이상이 보이면 캐시를 비운다
        assertThat(adminAlerts()).anyMatch(m -> m.contains("1.9998"));
        assertThat(userAlerts()).hasSize(1);
    }

    @Test
    void 비율_미정인_최근_분할은_분할일_뒤에_만든_전략까지_뺀다() {
        register(split(TQQQ, EX_DATE, null, StockSplitStatus.DETECTED), split(SOXL, LocalDate.of(2026, 11, 2), null, StockSplitStatus.DETECTED));
        observe(Map.of(TQQQ, "1", SOXL, "1"));
        BatchContext later = context(TQQQ); // 대기 기록이 없는 전략
        pending(tqqq);

        assertThat(guard.excludeBlocked(List.of(tqqq, later, soxl), TRADE_DATE, "개장 배치")).containsExactly(soxl); // SOXL 분할은 최근 창 밖

        assertThat(userAlerts()).hasSize(2)
                .anySatisfy(e -> assertThat(e.toString()).contains(tqqq.userProfile().userId().toString(), "주식분할 반영 전이라"))
                .anySatisfy(e -> assertThat(e.toString()).contains(later.userProfile().userId().toString(), "주식분할 여부를 확인하지 못해"));
    }

    @Test
    void 시세를_읽는_동안_해제한_분할로_보정을_걸지_않는다() {
        register(split(TQQQ, EX_DATE, StockSplitStatus.DETECTED));
        doAnswer(call -> {
            register(split(TQQQ, EX_DATE, StockSplitStatus.DISMISSED)); // HTTP 도중 관리자가 해제
            return Map.of(TQQQ, probe(EX_DATE, BigDecimal.ONE), SOXL, probe(EX_DATE, BigDecimal.ONE));
        }).when(marketData).probeSplits(any(), any());

        assertThat(exclude()).containsExactly(tqqq, soxl);

        verify(marketData, never()).overrideUnadjusted(any(), any(LocalDate.class), any(BigDecimal.class));
    }

    @Test
    void 등록_비율과_시세가_다르면_이미_환산한_전략도_뺀다() {
        register(split(TQQQ, EX_DATE, StockSplitStatus.DETECTED));
        observe(Map.of(TQQQ, "3", SOXL, "1"));

        assertThat(exclude()).containsExactly(soxl);
    }

    @Test
    void 분할_기록에_실패하면_그_종목만_뺀다() {
        observe(Map.of(TQQQ, "2", SOXL, "1"));
        doThrow(new IllegalStateException("DB 오류")).when(store).insertIfAbsent(any());

        assertThat(exclude()).containsExactly(soxl);
        assertThat(adminAlerts()).anyMatch(m -> m.contains("TQQQ"));
    }

    @Test
    void 해제한_분할은_다음_배치에서_다시_막지_않는다() {
        register(split(TQQQ, EX_DATE, StockSplitStatus.DISMISSED));
        observe(Map.of(TQQQ, "2", SOXL, "1"));

        assertThat(exclude()).containsExactly(tqqq, soxl);

        verify(store, never()).insertIfAbsent(any());
        verify(store, never()).ensurePending(any(), any());
    }

    @Test
    void 해제한_분할과_같은_날의_다른_비율은_기록을_바꾸지_않고_배치마다_막는다() {
        register(split(TQQQ, EX_DATE, StockSplitStatus.DISMISSED));
        observe(Map.of(TQQQ, "3", SOXL, "1"));

        assertThat(exclude()).containsExactly(soxl);
        assertThat(exclude()).containsExactly(soxl);

        verify(store, never()).ensurePending(any(), any());
        verify(store, never()).save(any());
        assertThat(adminAlerts()).filteredOn(m -> m.contains("TQQQ") && m.contains("해제한 분할이 있는데 시세가 분할처럼 움직여") && m.contains("다시 확정하고 전략별 반영까지")).hasSize(2);
        assertThat(userAlerts()).hasSize(2).allSatisfy(e -> assertThat(e.toString()).contains("주식분할 여부를 확인하지 못해"));
    }

    @Test
    void 비율_미정으로_감지된_분할을_해제하면_다시_막지_않는다() {
        register(new StockSplit(UUID.randomUUID(), TQQQ, EX_DATE, null, StockSplitSource.PRICE_CHECK, null, StockSplitStatus.DISMISSED));
        observe(Map.of(TQQQ, "1.99961", SOXL, "1"));

        assertThat(exclude()).containsExactly(tqqq, soxl);

        verify(store, never()).insertIfAbsent(any());
        verifyNoInteractions(publisher);
    }

    @Test
    void 조정이_늦으면_보정을_걸고_통과시킨다() {
        register(split(TQQQ, EX_DATE, StockSplitStatus.DETECTED));

        assertThat(exclude()).containsExactly(tqqq, soxl); // 환산을 마쳐 PENDING이 아니다

        verify(marketData).overrideUnadjusted(eq(TQQQ), eq(EX_DATE), eq(BigDecimal.TWO));
        verify(marketData, never()).overrideUnadjusted(eq(SOXL), any(), any());
    }

    @Test
    void 조정이_끝나면_보정을_해제한다() {
        // 재시작 등으로 이 가드가 보정을 건 적이 없어도 조정 전 값이 캐시에 남아 있을 수 있다
        register(split(TQQQ, EX_DATE, StockSplitStatus.DETECTED));
        observe(Map.of(TQQQ, "2", SOXL, "1"));

        exclude();

        verify(marketData).overrideUnadjusted(TQQQ, null, null);
        verify(marketData, never()).overrideUnadjusted(eq(SOXL), any(), any());
    }

    @Test
    void 분할일이_뒤로_바뀌면_걸어_둔_보정을_해제한다() {
        register(split(TQQQ, EX_DATE, StockSplitStatus.DETECTED));
        exclude();
        register(split(TQQQ, EX_DATE.plusDays(7), StockSplitStatus.DETECTED));

        exclude();

        verify(marketData).overrideUnadjusted(TQQQ, null, null);
    }

    @Test
    void 해제한_분할의_보정도_해제한다() {
        register(split(TQQQ, EX_DATE, StockSplitStatus.DISMISSED));

        exclude();

        verify(marketData).overrideUnadjusted(TQQQ, null, null);
    }

    // 보정을 건 뒤 분할이 바뀌고 시세까지 못 읽는 경우
    private void overrideThenLoseProbe(StockSplit changed) {
        register(split(TQQQ, EX_DATE, StockSplitStatus.DETECTED));
        exclude();
        verify(marketData).overrideUnadjusted(TQQQ, EX_DATE, BigDecimal.TWO);
        register(changed);
        doThrow(new MarketDataApiException("시세 조회에 실패했습니다.", null)).when(marketData).probeSplits(any(), any());
    }

    @Test
    void 근거_분할을_해제하면_시세를_못_읽어도_보정을_푼다() {
        overrideThenLoseProbe(split(TQQQ, EX_DATE, StockSplitStatus.DISMISSED));

        assertThat(exclude()).containsExactly(tqqq, soxl);

        verify(marketData).overrideUnadjusted(TQQQ, null, null);
    }

    @Test
    void 분할일을_미룬_뒤_시세를_못_읽어도_보정을_푼다() {
        overrideThenLoseProbe(split(TQQQ, EX_DATE.plusDays(7), StockSplitStatus.DETECTED));

        assertThat(exclude()).containsExactly(tqqq, soxl);

        verify(marketData).overrideUnadjusted(TQQQ, null, null);
    }

    @Test
    void 비율이_미정으로_바뀌면_옛_보정을_푼다() {
        overrideThenLoseProbe(split(TQQQ, EX_DATE, null, StockSplitStatus.DETECTED));
        assertThat(exclude()).containsExactly(soxl);
        verify(marketData).overrideUnadjusted(TQQQ, null, null);
    }

    @Test
    void 비율을_고치면_옛_보정을_푼다() {
        overrideThenLoseProbe(split(TQQQ, EX_DATE, new SplitRatio(BigDecimal.ONE, new BigDecimal("3")), StockSplitStatus.DETECTED));
        assertThat(exclude()).containsExactly(soxl);
        verify(marketData).overrideUnadjusted(TQQQ, null, null);
    }

    @Test
    void 최근_창을_벗어난_뒤에_해제해도_보정을_푼다() {
        register(split(TQQQ, EX_DATE, StockSplitStatus.DETECTED));
        exclude();
        register(split(TQQQ, EX_DATE, StockSplitStatus.DISMISSED));

        guard.excludeBlocked(List.of(tqqq), LocalDate.of(2026, 12, 8), "개장 배치"); // 분할일부터 16번째 거래일

        verify(marketData).overrideUnadjusted(TQQQ, null, null);
    }

    @Test
    void 근거_분할이_그대로면_시세를_못_읽어도_걸어_둔_보정을_둔다() {
        overrideThenLoseProbe(split(TQQQ, EX_DATE, StockSplitStatus.DETECTED));

        assertThat(exclude()).containsExactly(soxl);

        verify(marketData, never()).overrideUnadjusted(TQQQ, null, null);
    }

    @Test
    void 두_분할이_모두_조정_전이면_보정하지_않고_뺀다() {
        register(split(TQQQ, LocalDate.of(2026, 11, 10), StockSplitStatus.DETECTED), split(TQQQ, EX_DATE, StockSplitStatus.DETECTED));

        assertThat(exclude()).containsExactly(soxl);

        verify(marketData).overrideUnadjusted(TQQQ, null, null);
        verify(marketData, never()).overrideUnadjusted(eq(TQQQ), any(LocalDate.class), any(BigDecimal.class));
    }

    @Test
    void 시세를_못_읽으면_통과시키고_알린다() {
        // 최근 10개 세션 밖의 분할과 해제한 분할은 최근 분할이 아니다
        register(split(TQQQ, LocalDate.of(2026, 11, 2), StockSplitStatus.DETECTED), split(SOXL, EX_DATE, StockSplitStatus.DISMISSED));
        doThrow(new MarketDataApiException("시세 조회에 실패했습니다.", null)).when(marketData).probeSplits(any(), any());

        assertThat(exclude()).containsExactly(tqqq, soxl);

        assertThat(adminAlerts()).singleElement().satisfies(m -> assertThat(m).contains("TQQQ", "SOXL", "최근 분할 종목 []"));
        verify(marketData, never()).overrideUnadjusted(any(), any(), any());
    }

    @Test
    void 재시작_뒤_보정이_없는데_시세를_못_읽으면_최근_분할_종목을_뺀다() {
        register(split(TQQQ, LocalDate.of(2026, 11, 11), StockSplitStatus.DETECTED)); // 3개 세션 전
        doThrow(new MarketDataApiException("시세 조회에 실패했습니다.", null)).when(marketData).probeSplits(any(), any());

        guard.restoreOnStartup(); // 복구도 실패해 보정이 없다
        assertThat(exclude()).containsExactly(soxl);

        assertThat(adminAlerts()).anyMatch(m -> m.contains("최근 분할 종목 [TQQQ]만 막고"));
        verify(marketData, never()).overrideUnadjusted(any(), any(), any());
    }

    @Test
    void 최근_분할_창의_첫_세션이면_시세를_못_읽을_때_뺀다() {
        register(split(TQQQ, LocalDate.of(2026, 11, 3), StockSplitStatus.DETECTED)); // 이번 세션까지 10번째 세션
        observe(Map.of(SOXL, "1"));

        assertThat(exclude()).containsExactly(soxl);
    }

    @Test
    void 분할일_당일에_시세를_못_읽으면_뺀다() {
        register(split(TQQQ, EX_DATE, StockSplitStatus.DETECTED));
        observe(Map.of(SOXL, "1")); // TQQQ만 값이 없다

        assertThat(exclude()).containsExactly(soxl);

        assertThat(adminAlerts()).anyMatch(m -> m.contains("TQQQ"));
        assertThat(userAlerts()).hasSize(1);
        verify(marketData, never()).overrideUnadjusted(any(), any(), any());
    }

    @Test
    void 분할일_당일에_조회가_통째로_실패하면_그_종목만_뺀다() {
        register(split(TQQQ, EX_DATE, StockSplitStatus.DETECTED));
        doThrow(new MarketDataApiException("시세 조회에 실패했습니다.", null)).when(marketData).probeSplits(any(), any());

        assertThat(exclude()).containsExactly(soxl);
    }

    @Test
    void 분할_전날_마감_배치는_막지_않는다() {
        register(split(TQQQ, EX_DATE, StockSplitStatus.DETECTED));
        SplitGuard dayBefore = guardAt(Instant.parse("2026-11-13T20:30:00Z"), marketData); // 금요일 마감 30분 전

        assertThat(dayBefore.excludeBlocked(List.of(tqqq, soxl), LocalDate.of(2026, 11, 14), "마감 배치")).containsExactly(tqqq, soxl);

        verify(store, never()).ensurePending(any(), any());
        verify(marketData, never()).overrideUnadjusted(any(), any(), any());
    }

    @Test
    void 분할_목록을_읽지_못하면_전부_뺀다() {
        doThrow(new IllegalStateException("DB 오류")).when(store).findByTickersSince(any(), any());

        assertThat(exclude()).isEmpty();
        assertThat(adminAlerts()).isNotEmpty();
        assertThat(userAlerts()).hasSize(2);
    }

    @Test
    void 대기_전략을_읽지_못하면_전부_뺀다() {
        doThrow(new IllegalStateException("DB 오류")).when(store).findPendingStrategyIds(any());

        assertThat(exclude()).isEmpty();
    }

    @Test
    void 대기_기록을_만들지_못하면_그_종목만_뺀다() {
        register(split(TQQQ, EX_DATE, StockSplitStatus.DETECTED));
        observe(Map.of(TQQQ, "2", SOXL, "1"));
        doThrow(new IllegalStateException("DB 오류")).when(store).ensurePending(any(), any());

        assertThat(exclude()).containsExactly(soxl);
    }

    @Test
    void 캘린더가_없으면_전부_뺀다() {
        doThrow(new IllegalStateException("시장 세션 미적재")).when(calendar).findSession(any());

        assertThat(exclude()).isEmpty();
    }

    @Test
    void refreshPrices는_실패해도_예외를_던지지_않고_알린다() {
        doThrow(new IllegalStateException("DB 오류")).when(store).findByTickersSince(any(), any());

        assertThatCode(() -> guard.refreshPrices(List.of(TQQQ))).doesNotThrowAnyException();
        assertThat(adminAlerts()).hasSize(1);
    }

    // 시세는 지금 세션으로 판정한다 — 걸어 둔 보정은 그대로고 새 분할도 만들지 않는다
    @Test
    void refreshPrices는_지금_세션으로_판정해_걸어_둔_보정을_유지한다() {
        StockSplit split = split(TQQQ, EX_DATE, StockSplitStatus.DETECTED);
        register(split); // 관측 비율 1 = 아직 조정 전
        exclude();
        clearInvocations(store, marketData);

        guard.refreshPrices(List.of(TQQQ));

        verify(marketData).probeSplits(any(), eq(EX_DATE));
        verify(marketData).overrideUnadjusted(TQQQ, EX_DATE, BigDecimal.TWO);
        verify(marketData, never()).overrideUnadjusted(TQQQ, null, null);
        verify(store, never()).insertIfAbsent(any());
    }

    @Test
    void convertedAfter는_거래일의_미국_세션보다_뒤인_분할을_묻는다() {
        UUID id = tqqq.strategy().id();
        doReturn(Set.of(id)).when(store).findStrategyIdsAppliedAfter(List.of(id), EX_DATE.minusDays(3));

        assertThat(guard.convertedAfter(List.of(id), LocalDate.of(2026, 11, 14))).containsExactly(id);
        assertThat(guard.convertedAfter(List.of(id), TRADE_DATE)).isEmpty();
    }

    @Test
    void pendingIds는_발효한_분할의_대기_기록을_먼저_만든다() {
        StockSplit effective = split(TQQQ, EX_DATE, StockSplitStatus.DETECTED);
        StockSplit past = split(TQQQ, LocalDate.of(2026, 3, 2), StockSplitStatus.DETECTED);
        register(effective, past, split(TQQQ, EX_DATE.plusDays(1), StockSplitStatus.DETECTED), split(TQQQ, EX_DATE.minusDays(3), StockSplitStatus.DISMISSED),
                split(SOXL, EX_DATE, StockSplitStatus.DETECTED)); // 다른 종목은 보지 않는다
        pending(tqqq);
        SplitGuard atClose = guardAt(Instant.parse("2026-11-13T21:00:00Z"), marketData); // 직전 세션 마감 순간

        assertThat(atClose.pendingIds(TQQQ, List.of(tqqq.strategy().id()))).containsExactly(tqqq.strategy().id());

        var order = inOrder(store);
        order.verify(store).ensurePending(eq(effective), any());
        order.verify(store).findPendingStrategyIds(List.of(tqqq.strategy().id()));
        verify(store).ensurePending(eq(past), any());
        verify(store, times(2)).ensurePending(any(), any()); // 발효 전·해제한 분할은 만들지 않는다
    }

    // 대기 기록은 직전 세션 마감에 생기지만, 분할일보다 앞선 거래일의 체결은 분할 전 원장에 넣는 것이 맞다
    @ParameterizedTest
    @CsvSource({"2026-11-17,true", "2026-11-14,false", "2026-11-18,true"})
    void pendingAsOf는_그_거래일까지_적용된_분할만_본다(LocalDate tradeDate, boolean waiting) {
        StockSplit split = split(TQQQ, EX_DATE, StockSplitStatus.DETECTED);
        register(split);
        UUID id = tqqq.strategy().id();
        doAnswer(call -> split.exDate().isAfter(call.getArgument(1)) ? Set.of() : Set.of(id)).when(store).findPendingStrategyIds(any(), any());

        assertThat(guard.pendingAsOf(TQQQ, List.of(id), tradeDate)).isEqualTo(waiting ? Set.of(id) : Set.of());

        var order = inOrder(store); // 분할일이 지났는데 대기 기록이 없으면 먼저 만든다
        order.verify(store).ensurePending(eq(split), any());
        order.verify(store).findPendingStrategyIds(eq(List.of(id)), any());
    }

    @Test
    void pendingAsOf는_다른_종목의_분할을_건드리지_않고_실패를_숨기지_않는다() {
        register(split(SOXL, EX_DATE, StockSplitStatus.DETECTED));
        guard.pendingAsOf(TQQQ, List.of(tqqq.strategy().id()), TRADE_DATE);
        verify(store, never()).ensurePending(any(), any());

        doThrow(new IllegalStateException("DB 오류")).when(store).findPendingStrategyIds(any(), any());
        assertThatThrownBy(() -> guard.pendingAsOf(TQQQ, List.of(tqqq.strategy().id()), TRADE_DATE)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void pendingIds는_실패를_숨기지_않는다() {
        doThrow(new IllegalStateException("DB 오류")).when(store).findByTickersSince(any(), any());

        assertThatThrownBy(() -> guard.pendingIds(TQQQ, List.of(tqqq.strategy().id()))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void recentSplit은_최근_10개_세션_안의_해제하지_않은_분할이다() {
        StockSplit split = split(TQQQ, EX_DATE, StockSplitStatus.DETECTED);
        register(split, split(SOXL, EX_DATE, StockSplitStatus.DISMISSED));

        assertThat(guard.recentSplit(TQQQ, LocalDate.of(2026, 11, 14))).isEmpty();      // 분할일 전 세션
        assertThat(guard.recentSplit(TQQQ, TRADE_DATE)).contains(split);                 // 분할일
        assertThat(guard.recentSplit(TQQQ, LocalDate.of(2026, 11, 28))).contains(split); // 10번째 세션(11-27)
        assertThat(guard.recentSplit(TQQQ, LocalDate.of(2026, 12, 1))).isEmpty();        // 11번째 세션(11-30)
        assertThat(guard.recentSplit(SOXL, TRADE_DATE)).isEmpty();
    }

    // ── 증권사 현재가 검사 ──

    // 전일 종가 100에 대한 계좌별 현재가
    private static TradingPriceFetcher.PriceContext prices(Map<BatchContext, String> currents, StrategyTicker... substituted) {
        Map<PriceKey, PriceSnapshot> snapshots = currents.entrySet().stream().collect(Collectors.toMap(e -> PriceKey.of(e.getKey()),
                e -> new PriceSnapshot(new BigDecimal(e.getValue()), new BigDecimal("100"))));
        return new TradingPriceFetcher.PriceContext(List.of(TQQQ, SOXL), snapshots, Set.of(substituted), null);
    }

    private List<BatchContext> excludeAbnormal(String tqqqCurrent) {
        return guard.excludeAbnormalPrices(List.of(tqqq, soxl), prices(Map.of(tqqq, tqqqCurrent, soxl, "100")), TRADE_DATE);
    }

    // 삽입하면 다음 조회부터 그 분할이 보인다
    private StockSplit registerOnInsert() {
        StockSplit created = new StockSplit(UUID.randomUUID(), TQQQ, EX_DATE, null, StockSplitSource.BROKER_PRICE, null, StockSplitStatus.DETECTED);
        doAnswer(_ -> {
            register(created);
            return true;
        }).when(store).insertIfAbsent(any());
        return created;
    }

    @ParameterizedTest
    @ValueSource(strings = {"54", "54.99", "175.01", "176"})
    void 증권사_현재가가_전일종가의_절반이면_비율_미정_분할을_만들고_뺀다(String current) {
        StockSplit created = registerOnInsert();

        assertThat(excludeAbnormal(current)).containsExactly(soxl);

        verify(store).insertIfAbsent(new StockSplit(null, TQQQ, EX_DATE, null, StockSplitSource.BROKER_PRICE, null, StockSplitStatus.DETECTED));
        verify(store).ensurePending(created, Instant.parse("2026-11-16T05:00:00Z"));
        verify(marketData).overrideUnadjusted(TQQQ, null, null); // 조정 전 전일 종가가 캐시에 남지 않게
        assertThat(adminAlerts()).anyMatch(m -> m.contains("[주식분할 감지]") && m.contains("TQQQ"));
        assertThat(userAlerts()).singleElement().satisfies(e -> assertThat(e.userId()).isEqualTo(tqqq.userProfile().userId()));
    }

    @ParameterizedTest
    @ValueSource(strings = {"55", "56", "100", "174", "175"})
    void 현재가가_기준_안이면_통과한다(String current) {
        assertThat(excludeAbnormal(current)).containsExactly(tqqq, soxl);

        verify(store, never()).insertIfAbsent(any());
        verify(store, never()).ensurePending(any(), any());
        verify(store, never()).save(any());
        verifyNoInteractions(publisher);
    }

    // 등록된 분할일이 실제보다 하루 이르면 증권사 가격은 아직 분할 전이다 — 조정한 전일 종가 100에 대해 3:2는 150, 4:3은 133, 2:3 병합은 67 근처다
    @ParameterizedTest
    @CsvSource({"2, 3, 150", "2, 3, 135", "2, 3, 165", "2, 3, 122.48", "3, 4, 133.33", "3, 4, 120", "3, 4, 115.48", "3, 2, 66.67", "3, 2, 73.33", "3, 2, 81.64"})
    void 분할일에_현재가가_분할_전_가격에_더_가까우면_빼고_분할일을_확인하게_한다(BigDecimal from, BigDecimal to, String current) {
        register(split(TQQQ, EX_DATE, new SplitRatio(from, to), StockSplitStatus.DETECTED));

        assertThat(excludeAbnormal(current)).containsExactly(soxl);

        verify(store, never()).insertIfAbsent(any());
        verify(store, never()).save(any());
        assertThat(adminAlerts()).anyMatch(m -> m.contains("[주식분할 날짜 확인]") && m.contains("TQQQ") && m.contains(EX_DATE.toString())
                && m.contains("이르게 등록") && m.contains("분할일을 확인"));
        assertThat(userAlerts()).singleElement().satisfies(e -> assertThat(e.userId()).isEqualTo(tqqq.userProfile().userId()));
    }

    @ParameterizedTest
    @CsvSource({"2, 3, 90", "2, 3, 110", "2, 3, 122.47", "3, 4, 90", "3, 4, 110", "3, 4, 115.47", "3, 2, 90", "3, 2, 110", "3, 2, 81.65"})
    void 분할일의_보통_등락은_통과한다(BigDecimal from, BigDecimal to, String current) {
        register(split(TQQQ, EX_DATE, new SplitRatio(from, to), StockSplitStatus.DETECTED));

        assertThat(excludeAbnormal(current)).containsExactly(tqqq, soxl);

        verifyNoInteractions(publisher);
    }

    // 등록된 분할일이 실제보다 하루 늦으면 증권사 가격은 이미 분할 뒤다 — 조정 전 전일 종가 100에 대해 3:2는 67, 4:3은 75, 2:3 병합은 150 근처다
    @ParameterizedTest
    @CsvSource({"2, 3, 66.67", "2, 3, 73", "2, 3, 81.64", "3, 4, 75", "3, 4, 86.60", "3, 2, 150", "3, 2, 122.48"})
    void 분할일_직전_세션에_현재가가_이미_분할_뒤_가격에_가까우면_빼고_분할일을_확인하게_한다(BigDecimal from, BigDecimal to, String current) {
        register(split(TQQQ, NEXT_SESSION, new SplitRatio(from, to), StockSplitStatus.DETECTED));

        assertThat(excludeAbnormal(current)).containsExactly(soxl);

        verify(store, never()).insertIfAbsent(any());
        assertThat(adminAlerts()).anyMatch(m -> m.contains("[주식분할 날짜 확인]") && m.contains("TQQQ") && m.contains("늦게 등록"));
    }

    @ParameterizedTest
    @CsvSource({"2, 3, 81.65", "2, 3, 100", "2, 3, 120", "3, 4, 86.61", "3, 2, 122.47", "3, 2, 85"})
    void 분할일_직전_세션의_보통_등락은_통과한다(BigDecimal from, BigDecimal to, String current) {
        register(split(TQQQ, NEXT_SESSION, new SplitRatio(from, to), StockSplitStatus.DETECTED));

        assertThat(excludeAbnormal(current)).containsExactly(tqqq, soxl);

        verifyNoInteractions(publisher);
    }

    @Test
    void 금요일_세션도_월요일_분할일이_늦게_등록됐는지_본다() {
        register(split(TQQQ, EX_DATE, new SplitRatio(new BigDecimal("2"), new BigDecimal("3")), StockSplitStatus.DETECTED));

        assertThat(guard.excludeAbnormalPrices(List.of(tqqq, soxl), prices(Map.of(tqqq, "67", soxl, "100")), LocalDate.of(2026, 11, 14))).containsExactly(soxl);

        assertThat(adminAlerts()).anyMatch(m -> m.contains("늦게 등록"));
    }

    @Test
    void 해제했거나_비율_미정이거나_더_뒤의_분할이면_이미_분할_뒤_가격인지_보지_않는다() {
        SplitRatio threeForTwo = new SplitRatio(new BigDecimal("2"), new BigDecimal("3"));
        for (StockSplit other : List.of(split(TQQQ, NEXT_SESSION, threeForTwo, StockSplitStatus.DISMISSED), split(TQQQ, NEXT_SESSION, null, StockSplitStatus.DETECTED),
                split(TQQQ, NEXT_SESSION.plusDays(1), threeForTwo, StockSplitStatus.DETECTED))) {
            register(other);
            assertThat(excludeAbnormal("67")).containsExactly(tqqq, soxl);
        }
        verifyNoInteractions(publisher);
    }

    @Test
    void 해제했거나_비율_미정이거나_다른_날의_분할이면_분할_전_가격인지_보지_않는다() {
        SplitRatio threeForTwo = new SplitRatio(new BigDecimal("2"), new BigDecimal("3"));
        for (StockSplit other : List.of(split(TQQQ, EX_DATE, threeForTwo, StockSplitStatus.DISMISSED), split(TQQQ, EX_DATE, null, StockSplitStatus.DETECTED),
                split(TQQQ, LocalDate.of(2026, 11, 13), threeForTwo, StockSplitStatus.DETECTED), split(TQQQ, LocalDate.of(2026, 11, 17), threeForTwo, StockSplitStatus.DETECTED))) {
            register(other);
            assertThat(excludeAbnormal("149")).containsExactly(tqqq, soxl);
        }
        verifyNoInteractions(publisher);
    }

    // 공급자가 이미 조정했으면 그 값을, 아니면 excludeBlocked가 건 보정으로 나눈 값을 전일 종가로 읽는다 — 어느 쪽이든 기준은 100이다
    @ParameterizedTest
    @CsvSource({"1.5, 100", "1, 150"})
    void 공급자의_조정_여부와_관계없이_같은_기준으로_판정한다(String observedRatio, BigDecimal providerClose) {
        register(split(TQQQ, EX_DATE, new SplitRatio(new BigDecimal("2"), new BigDecimal("3")), StockSplitStatus.DETECTED));
        observe(Map.of(TQQQ, observedRatio, SOXL, "1"));
        AtomicReference<BigDecimal> divisor = new AtomicReference<>(BigDecimal.ONE);
        doAnswer(call -> {
            BigDecimal applied = call.getArgument(2);
            divisor.set(applied == null ? BigDecimal.ONE : applied);
            return null;
        }).when(marketData).overrideUnadjusted(eq(TQQQ), any(), any());

        assertThat(exclude()).containsExactly(tqqq, soxl);
        BigDecimal prevClose = providerClose.divide(divisor.get(), 2, RoundingMode.HALF_UP);

        assertThat(excludeTqqq("150", prevClose)).isEmpty();            // 아직 분할 전
        assertThat(excludeTqqq("110", prevClose)).containsExactly(tqqq); // 분할 뒤
    }

    private List<BatchContext> excludeTqqq(String current, BigDecimal prevClose) {
        var snapshots = Map.of(PriceKey.of(tqqq), new PriceSnapshot(new BigDecimal(current), prevClose));
        return guard.excludeAbnormalPrices(List.of(tqqq), new TradingPriceFetcher.PriceContext(List.of(TQQQ), snapshots, Set.of(), null), TRADE_DATE);
    }

    @Test
    void 분할일_검사용_분할을_읽지_못하면_뺀다() {
        doThrow(new IllegalStateException("DB 오류")).when(store).findByTickersSince(eq(List.of(TQQQ)), any());

        assertThat(excludeAbnormal("100")).containsExactly(soxl);
    }

    @Test
    void 한_계좌의_현재가만_이상해도_그_종목_전략을_모두_뺀다() {
        registerOnInsert();
        BatchContext normal = context(TQQQ);
        BatchContext unread = context(TQQQ); // 현재가를 못 읽은 계좌

        assertThat(guard.excludeAbnormalPrices(List.of(normal, tqqq, unread, soxl), prices(Map.of(normal, "100", tqqq, "50", soxl, "100")), TRADE_DATE))
                .containsExactly(soxl);

        verify(store, times(1)).insertIfAbsent(any());
        assertThat(userAlerts()).hasSize(3);
    }

    @Test
    void 현재가가_없는_종목은_판정하지_않는다() {
        assertThat(guard.excludeAbnormalPrices(List.of(tqqq, soxl), prices(Map.of()), TRADE_DATE)).containsExactly(tqqq, soxl);

        verifyNoInteractions(store, positionStore, publisher);
    }

    // ── 전일 종가를 현재가로 대체한 종목 ── 직전 세션은 11-13(금), 마감은 뉴욕 16:00이다

    private static final Instant LAST_CLOSE = Instant.parse("2026-11-13T21:00:00Z");

    private static CyclePosition ledger(BatchContext ctx, String close, String holdings, Instant createdAt) {
        return aCyclePosition().strategyCycleId(ctx.currentCycle().id()).closingPrice(close == null ? null : new BigDecimal(close))
                .holdings(new BigDecimal(holdings)).createdAt(createdAt).build();
    }

    // 전일 종가 조회가 실패한 배치 — 스냅샷의 전일 종가가 현재가와 같다
    private List<BatchContext> excludeSubstituted(String current, List<BatchContext> contexts, CyclePosition... ledger) {
        doReturn(List.of(ledger).stream().collect(Collectors.toMap(CyclePosition::strategyCycleId, p -> p))).when(positionStore).findLatestByCycleIds(any());
        BigDecimal price = new BigDecimal(current);
        var snapshots = contexts.stream().collect(Collectors.toMap(PriceKey::of, _ -> new PriceSnapshot(price, price)));
        return guard.excludeAbnormalPrices(contexts, new TradingPriceFetcher.PriceContext(List.of(TQQQ), snapshots, Set.of(TQQQ), null), TRADE_DATE);
    }

    @ParameterizedTest
    @ValueSource(strings = {"50", "200"})
    void 전일종가를_대체했으면_원장_종가로_분할을_잡는다(String current) {
        StockSplit created = registerOnInsert();

        assertThat(excludeSubstituted(current, List.of(tqqq), ledger(tqqq, "100", "10", LAST_CLOSE))).isEmpty();

        verify(store).ensurePending(created, Instant.parse("2026-11-16T05:00:00Z"));
        assertThat(adminAlerts()).anyMatch(m -> m.contains("[주식분할 감지]") && m.contains("TQQQ"));
    }

    @Test
    void 대체했어도_원장_종가와_가까우면_통과한다() {
        assertThat(excludeSubstituted("90", List.of(tqqq), ledger(tqqq, "100", "10", LAST_CLOSE))).containsExactly(tqqq);

        verifyNoInteractions(publisher);
    }

    @Test
    void 대체했고_직전_세션의_원장_종가가_없으면_등록하지_않고_뺀다() {
        for (CyclePosition unusable : List.of(ledger(tqqq, null, "10", LAST_CLOSE), ledger(tqqq, "100", "10", LAST_CLOSE.minusSeconds(1)))) {
            clearInvocations(publisher);
            assertThat(excludeSubstituted("100", List.of(tqqq), unusable)).isEmpty();
            assertThat(adminAlerts()).anyMatch(m -> m.contains("[주식분할 검사 불가]") && m.contains("TQQQ"));
        }
        assertThat(excludeSubstituted("100", List.of(tqqq))).isEmpty(); // 원장 행이 없다
        verify(store, never()).insertIfAbsent(any());
    }

    // 몇 달 전에 끝난 사이클을 오늘 재개하면 옛 종가가 오늘 저장한 행에 들어간다
    @Test
    void 방금_재개한_전략의_옛_종가를_분할로_보지_않는다() {
        doReturn(false).when(batchRunStore).isReported(any(), eq(tqqq.strategy().id()));
        BatchContext active = context(TQQQ);
        CyclePosition reopened = ledger(tqqq, "40", "0", BEFORE_OPEN);

        assertThat(excludeSubstituted("90", List.of(tqqq), reopened)).containsExactly(tqqq);
        assertThat(excludeSubstituted("90", List.of(tqqq, active), reopened, ledger(active, "91", "10", LAST_CLOSE))).containsExactly(tqqq, active);

        verify(store, never()).insertIfAbsent(any());
        verifyNoInteractions(publisher);
    }

    @Test
    void 보유가_없는_새_전략은_원장_종가가_없어도_통과한다() {
        assertThat(excludeSubstituted("100", List.of(tqqq), ledger(tqqq, null, "0", LAST_CLOSE))).containsExactly(tqqq);

        verifyNoInteractions(publisher);
    }

    @Test
    void 원장_종가가_없는_전략은_같은_종목의_다른_전략으로_판정한다() {
        BatchContext resumed = context(TQQQ); // 재개한 지 얼마 안 돼 종가가 오래됐다
        CyclePosition stale = ledger(resumed, "40", "10", LAST_CLOSE.minusSeconds(1));
        CyclePosition fresh = ledger(tqqq, "100", "10", LAST_CLOSE);

        assertThat(excludeSubstituted("100", List.of(resumed, tqqq), stale, fresh)).containsExactly(resumed, tqqq);
        verifyNoInteractions(publisher);

        registerOnInsert();
        assertThat(excludeSubstituted("50", List.of(resumed, tqqq), stale, fresh)).isEmpty();
    }

    @Test
    void 원장_종가를_읽지_못하면_대체한_종목만_뺀다() {
        doThrow(new IllegalStateException("DB 오류")).when(positionStore).findLatestByCycleIds(any());

        assertThat(guard.excludeAbnormalPrices(List.of(tqqq, soxl), prices(Map.of(tqqq, "100", soxl, "100"), TQQQ), TRADE_DATE)).containsExactly(soxl);
    }

    @Test
    void 환산한_전략도_현재가_기준이_다르면_기록을_바꾸지_않고_뺀다() {
        register(split(TQQQ, EX_DATE, StockSplitStatus.DETECTED)); // 이미 있으므로 insertIfAbsent는 false

        assertThat(excludeAbnormal("200")).containsExactly(soxl);

        verify(store, never()).save(any());
        assertThat(adminAlerts()).anyMatch(m -> m.contains("이미 등록된 분할") && m.contains("TQQQ"));
        assertThat(userAlerts()).hasSize(1);
    }

    @Test
    void 걸어_둔_비율_보정은_현재가_이상으로_풀지_않는다() {
        register(split(TQQQ, EX_DATE, StockSplitStatus.DETECTED));
        exclude(); // 조정이 늦어 보정을 건다

        excludeAbnormal("200");

        verify(marketData, never()).overrideUnadjusted(TQQQ, null, null);
    }

    @Test
    void 개장에_감지한_급락을_해제하면_마감은_통과한다() {
        observe(Map.of(TQQQ, "1", SOXL, "1")); // 공용 시세에는 분할이 없다
        StockSplit created = registerOnInsert();
        assertThat(excludeAbnormal("54")).containsExactly(soxl);
        assertThat(adminAlerts()).anyMatch(m -> m.contains("[주식분할 감지]") && m.contains("실제 가격 변동이면") && m.contains("해제"));
        assertThat(exclude()).containsExactly(soxl); // 해제 전에는 다음 배치도 막힌다

        register(new StockSplit(created.id(), TQQQ, EX_DATE, null, StockSplitSource.BROKER_PRICE, null, StockSplitStatus.DISMISSED));
        clearInvocations(store, publisher);

        assertThat(exclude()).containsExactly(tqqq, soxl);
        Logger logger = (Logger) LoggerFactory.getLogger(SplitGuard.class);
        ListAppender<ILoggingEvent> logs = attach(logger);
        try {
            assertThat(excludeAbnormal("54")).containsExactly(tqqq, soxl);
            assertThat(logs.list).singleElement().satisfies(e -> {
                assertThat(e.getLevel()).isEqualTo(Level.WARN);
                assertThat(e.getFormattedMessage()).contains("TQQQ", "0.54", "해제한 분할", TRADE_DATE.toString());
            });
        } finally {
            logger.detachAppender(logs);
        }
        verify(store, never()).insertIfAbsent(any());
        verify(store, never()).ensurePending(any(), any());
        verifyNoInteractions(publisher);
    }

    @ParameterizedTest
    @ValueSource(strings = {"33", "50", "200"}) // 50은 비율과 정확히 맞는다 — 실제 분할을 잘못 해제한 경우다
    void 비율이_있는_분할을_해제했으면_현재가_이상을_뺀다(String current) {
        register(split(TQQQ, EX_DATE, StockSplitStatus.DISMISSED));

        assertThat(excludeAbnormal(current)).containsExactly(soxl);

        verify(store, never()).ensurePending(any(), any());
        verify(store, never()).save(any());
        assertThat(adminAlerts()).anyMatch(m -> m.contains("[주식분할 비율 확인]") && m.contains("TQQQ") && m.contains("해제한 분할이 있는데 시세가 분할처럼 움직여") && m.contains("다시 확정하고 전략별 반영까지"));
    }

    @Test
    void 다른_날_해제한_분할은_오늘의_현재가_이상을_통과시키지_않는다() {
        register(split(TQQQ, LocalDate.of(2026, 11, 13), null, StockSplitStatus.DISMISSED));

        assertThat(excludeAbnormal("54")).containsExactly(soxl);
    }

    @Test
    void 해제_여부를_읽지_못하면_뺀다() {
        doThrow(new IllegalStateException("DB 오류")).when(store).findByTickersSince(eq(List.of(TQQQ)), any());

        assertThat(excludeAbnormal("54")).containsExactly(soxl);
    }

    @Test
    void 현재가_이상을_기록하지_못해도_뺀다() {
        doThrow(new IllegalStateException("DB 오류")).when(store).insertIfAbsent(any());

        assertThat(excludeAbnormal("50")).containsExactly(soxl);
        assertThat(userAlerts()).hasSize(1);
    }

    private static ListAppender<ILoggingEvent> attach(Logger logger) {
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        return logs;
    }

    @Test
    void 기준에_가까운_비율은_통과시키고_로그를_남긴다() {
        Logger logger = (Logger) LoggerFactory.getLogger(SplitGuard.class);
        ListAppender<ILoggingEvent> logs = attach(logger);
        try {
            for (String current : List.of("55", "65", "150", "175")) {
                logs.list.clear();
                assertThat(excludeAbnormal(current)).containsExactly(tqqq, soxl);
                assertThat(logs.list).singleElement().satisfies(e -> {
                    assertThat(e.getLevel()).isEqualTo(Level.WARN);
                    assertThat(e.getFormattedMessage()).contains("TQQQ", new BigDecimal(current).movePointLeft(2).toPlainString(), TRADE_DATE.toString());
                });
            }
            logs.list.clear();
            excludeAbnormal("66");
            excludeAbnormal("149");
            assertThat(logs.list).isEmpty();
        } finally {
            logger.detachAppender(logs);
        }
    }

    // ── PRIVACY 기준표 ──

    private static PrivacyTradeBase privacyBase(String avgPrice, String... prices) {
        return new PrivacyTradeBase(UUID.randomUUID(), new BigDecimal(avgPrice), 10, BigDecimal.ZERO, new BigDecimal("10000"),
                List.of(prices).stream().map(p -> new PrivacyTradeBase.PrivacyTrade(TRADE_DATE, SOXL, OrderType.LIMIT, OrderDirection.BUY, 1, new BigDecimal(p))).toList());
    }

    private PrivacyTradeBase screen(PrivacyTradeBase base, String prevClose) {
        return guard.screenPrivacyBase(base, TRADE_DATE, prevClose == null ? null : new BigDecimal(prevClose));
    }

    @Test
    void 최근_분할이_없으면_기준표를_그대로_쓴다() {
        register(split(SOXL, EX_DATE, StockSplitStatus.DISMISSED), split(TQQQ, EX_DATE, StockSplitStatus.DETECTED), split(SOXL, LocalDate.of(2026, 11, 2), StockSplitStatus.DETECTED));
        PrivacyTradeBase base = privacyBase("100", "96", "104");

        assertThat(screen(base, null)).isSameAs(base);
        assertThat(screen(null, null)).isNull();
        verifyNoInteractions(publisher, privacyTradePort);
    }

    @Test
    void 분할_전_기준표면_쓰지_않고_관리자에게_알린다() {
        register(split(SOXL, EX_DATE, StockSplitStatus.DETECTED));

        assertThat(screen(privacyBase("49", "96", "104"), "50")).isNull();

        assertThat(adminAlerts()).singleElement().satisfies(m -> assertThat(m).contains("SOXL", "기준표", "맞는 표일 수도", TRADE_DATE.toString()));
        assertThat(userAlerts()).isEmpty();
    }

    @Test
    void 분할_첫_거래일_전의_마지막_기준표와_평단을_비교한다() {
        register(split(SOXL, EX_DATE, StockSplitStatus.DETECTED));
        doReturn(Map.of(LocalDate.of(2026, 11, 13), privacyBase("50", "50"), LocalDate.of(2026, 11, 14), privacyBase("100", "96")))
                .when(privacyTradePort).findTradesBetween(TRADE_DATE.minusDays(30), TRADE_DATE.minusDays(1));
        PrivacyTradeBase converted = privacyBase("49", "48", "52");

        assertThat(screen(converted, "50")).isSameAs(converted);
        verifyNoInteractions(publisher);
        assertThat(screen(privacyBase("98", "48", "52"), "50")).isNull();
        assertThat(adminAlerts()).hasSize(1);
    }

    @Test
    void 판정할_수_없으면_기준표를_쓰지_않는다() {
        PrivacyTradeBase base = privacyBase("49", "48", "52");
        register(split(SOXL, EX_DATE, StockSplitStatus.DETECTED));
        assertThat(screen(base, null)).isNull(); // 전일 종가 없음
        register(split(SOXL, EX_DATE, null, StockSplitStatus.DETECTED));
        assertThat(screen(base, "50")).isNull(); // 비율 미정
        doThrow(new IllegalStateException("DB 오류")).when(store).findByTickersSince(any(), any());
        assertThat(screen(base, "50")).isNull(); // 조회 실패

        assertThat(adminAlerts()).hasSize(3);
    }

    // ── 재시작 ──

    @Test
    void 재시작하면_최근_분할의_보정을_다시_건다() {
        register(split(TQQQ, EX_DATE, StockSplitStatus.DETECTED));
        MarketDataClient before = alpacaClient(true);
        guardAt(BEFORE_OPEN, before).refreshPrices(List.of(TQQQ));

        MarketDataClient after = alpacaClient(true);
        guardAt(BEFORE_OPEN, after).restoreOnStartup();

        DailyCandleQuery query = DailyCandleQuery.range(LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 13), DailyCandleQuery.Adjustment.ALL);
        assertThat(after.closesBefore(List.of(TQQQ), EX_DATE).get(TQQQ)).isEqualByComparingTo("50");
        assertThat(after.closesBefore(List.of(TQQQ), EX_DATE)).isEqualTo(before.closesBefore(List.of(TQQQ), EX_DATE));
        assertThat(after.dailyCandles("TQQQ", query)).hasSize(10).isEqualTo(before.dailyCandles("TQQQ", query));
    }

    @Test
    void 재시작_때_시세를_못_읽으면_알리고_기동은_계속한다() {
        register(split(TQQQ, EX_DATE, StockSplitStatus.DETECTED));

        assertThatCode(() -> guardAt(BEFORE_OPEN, alpacaClient(false)).restoreOnStartup()).doesNotThrowAnyException();

        assertThat(adminAlerts()).anyMatch(m -> m.contains("TQQQ"));
    }

    @Test
    void 재시작_때_저장소나_캘린더가_실패해도_기동은_계속한다() {
        doThrow(new IllegalStateException("DB 오류")).when(store).findByTickersSince(any(), any());

        assertThatCode(guard::restoreOnStartup).doesNotThrowAnyException();
        assertThat(adminAlerts()).hasSize(1);
    }

    @Test
    void 재시작_때_최근_분할이_없으면_시세를_부르지_않는다() {
        register(split(TQQQ, LocalDate.of(2026, 10, 1), StockSplitStatus.DETECTED));

        guard.restoreOnStartup();

        verifyNoInteractions(marketData, publisher);
    }

    // 11-02~11-13 평일 종가가 모두 100인 실제 시세 클라이언트
    private static MarketDataClient alpacaClient(boolean available) {
        String bars = LocalDate.of(2026, 11, 2).datesUntil(EX_DATE).filter(d -> d.getDayOfWeek().getValue() <= 5)
                .map(d -> "{\"t\":\"" + d + "T05:00:00Z\",\"o\":100,\"h\":100,\"l\":100,\"c\":100,\"v\":1}").collect(Collectors.joining(","));
        return MarketDataClientFixture.answeringBars(available ? "{\"bars\":{\"TQQQ\":[" + bars + "]},\"next_page_token\":null}" : null,
                Clock.fixed(BEFORE_OPEN, TimeZones.KST));
    }

    // ── 원장 편집 ──

    private static final String PENDING_REJECT = "주식분할 반영이 끝나지 않아 처리할 수 없습니다.";
    private static final String WINDOW_REJECT = "주식분할일 장 마감 뒤에 처리할 수 있습니다.";
    private static final Instant EFFECTIVE_AT = Instant.parse("2026-11-13T21:00:00Z"); // 직전 세션(금) 마감
    private static final Instant SETTLED_AT = Instant.parse("2026-11-16T21:00:00Z");   // 분할일 마감

    private static void assertRejected(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String message) {
        assertThatThrownBy(call).isExactlyInstanceOf(IllegalStateException.class).hasMessage(message);
    }

    @Test
    void requireNoPending은_반영_대기면_거절하고_환산_뒤에는_분할일에도_허용한다() {
        register(split(TQQQ, EX_DATE, StockSplitStatus.DETECTED));
        pending(tqqq);
        assertRejected(() -> guard.requireNoPending(tqqq.strategy()), PENDING_REJECT);
        assertRejected(() -> guard.validateNoPending(tqqq.strategy()), PENDING_REJECT);

        pending(); // 환산이 끝났다
        assertThatCode(() -> guard.requireNoPending(tqqq.strategy())).doesNotThrowAnyException();
        assertThatCode(() -> guard.validateNoPending(tqqq.strategy())).doesNotThrowAnyException();
        verifyNoInteractions(marketData); // 트랜잭션 안에서 부르므로 HTTP가 없다
    }

    @Test
    void requireLedgerEditable은_대기면_시각과_관계없이_거절한다() {
        register(split(TQQQ, EX_DATE, StockSplitStatus.DETECTED));
        pending(tqqq);
        SplitGuard later = guardAt(SETTLED_AT.plusSeconds(86_400), marketData);

        assertRejected(() -> later.requireLedgerEditable(tqqq.strategy()), PENDING_REJECT);
        assertRejected(() -> later.validateLedgerEditable(tqqq.strategy()), PENDING_REJECT);
    }

    @Test
    void 환산_뒤_원장_편집은_발효부터_분할일_마감_직전까지_거절한다() {
        register(split(TQQQ, EX_DATE, StockSplitStatus.DETECTED));
        pending();
        for (Instant inside : List.of(EFFECTIVE_AT, BEFORE_OPEN, SETTLED_AT.minusSeconds(1))) {
            SplitGuard at = guardAt(inside, marketData);
            assertRejected(() -> at.requireLedgerEditable(tqqq.strategy()), WINDOW_REJECT);
            assertRejected(() -> at.validateLedgerEditable(tqqq.strategy()), WINDOW_REJECT);
            assertRejected(() -> at.requireRegistrable(TQQQ), WINDOW_REJECT);
            assertThatCode(() -> at.requireLedgerEditable(soxl.strategy())).doesNotThrowAnyException(); // 다른 종목
            assertThatCode(() -> at.requireRegistrable(SOXL)).doesNotThrowAnyException();
        }
        for (Instant outside : List.of(EFFECTIVE_AT.minusSeconds(1), SETTLED_AT)) {
            SplitGuard at = guardAt(outside, marketData);
            assertThatCode(() -> at.requireLedgerEditable(tqqq.strategy())).doesNotThrowAnyException();
            assertThatCode(() -> at.validateLedgerEditable(tqqq.strategy())).doesNotThrowAnyException();
            assertThatCode(() -> at.requireRegistrable(TQQQ)).doesNotThrowAnyException();
        }
        verifyNoInteractions(marketData);
    }

    @Test
    void 해제한_분할은_원장_편집을_막지_않는다() {
        register(split(TQQQ, EX_DATE, StockSplitStatus.DISMISSED));
        pending();

        assertThatCode(() -> guard.requireLedgerEditable(tqqq.strategy())).doesNotThrowAnyException();
        assertThatCode(() -> guard.requireRegistrable(TQQQ)).doesNotThrowAnyException();
    }

    // 검증 요청은 읽기 전용 트랜잭션에서 돈다 — 대기 기록을 만들면 DB가 거절한다
    @Test
    void 검증용_검사는_대기_기록을_만들지_않는다() {
        register(split(TQQQ, EX_DATE, StockSplitStatus.DETECTED));
        pending(tqqq);

        assertRejected(() -> guard.validateLedgerEditable(tqqq.strategy()), PENDING_REJECT);
        verify(store, never()).ensurePending(any(), any());

        assertRejected(() -> guard.requireLedgerEditable(tqqq.strategy()), PENDING_REJECT);
        verify(store).ensurePending(any(), any());
    }

    @Test
    void 캘린더가_없어도_지난_분할과_먼_분할은_편집을_막지_않고_임박한_분할은_거절한다() {
        doThrow(new IllegalStateException("시장 세션 미적재")).when(calendar).findSession(any());
        pending();
        register(split(TQQQ, EX_DATE.minusDays(200), StockSplitStatus.DETECTED), split(TQQQ, EX_DATE.plusDays(40), StockSplitStatus.DETECTED));

        assertThatCode(() -> guard.requireLedgerEditable(tqqq.strategy())).doesNotThrowAnyException();
        assertThatCode(() -> guard.requireRegistrable(TQQQ)).doesNotThrowAnyException();
        assertThatCode(() -> guard.requireSameSplitBasis(tqqq.strategy(), List.of(TRADE_DATE.minusDays(30)))).doesNotThrowAnyException();

        register(split(TQQQ, EX_DATE.plusDays(1), StockSplitStatus.DETECTED)); // 발효했는지 알 수 없다
        assertRejected(() -> guard.requireNoPending(tqqq.strategy()), "시장 세션 미적재");
        assertRejected(() -> guard.requireRegistrable(TQQQ), "시장 세션 미적재");
        assertThatCode(() -> guard.requireRegistrable(SOXL)).doesNotThrowAnyException();
    }

    // 저장소처럼 분할일로 거르는 대기·반영 기록
    private void applications(Set<LocalDate> pendingExDates, Set<LocalDate> appliedExDates) {
        Set<UUID> id = Set.of(tqqq.strategy().id());
        doAnswer(call -> pendingExDates.stream().anyMatch(d -> !d.isAfter(call.getArgument(1))) ? id : Set.of())
                .when(store).findPendingStrategyIds(any(), any());
        doAnswer(call -> appliedExDates.stream().anyMatch(d -> d.isAfter(call.getArgument(1))) ? id : Set.of())
                .when(store).findStrategyIdsAppliedAfter(any(), any());
    }

    @Test
    void 수동_보정은_대기면_분할일_전_거래일만_환산_뒤면_분할일_이후만_받는다() {
        String waiting = "주식분할을 반영하기 전이라 분할일 이후 거래일의 체결은 보정할 수 없습니다.";
        String converted = "주식분할을 이미 반영해 분할일 전 거래일의 체결은 보정할 수 없습니다.";
        LocalDate dayBefore = TRADE_DATE.minusDays(1);
        register(split(TQQQ, EX_DATE, StockSplitStatus.DETECTED));

        applications(Set.of(EX_DATE), Set.of());
        assertThatCode(() -> guard.requireSameSplitBasis(tqqq.strategy(), List.of(dayBefore))).doesNotThrowAnyException();
        assertRejected(() -> guard.requireSameSplitBasis(tqqq.strategy(), List.of(TRADE_DATE)), waiting);
        assertRejected(() -> guard.requireSameSplitBasis(tqqq.strategy(), List.of(TRADE_DATE, dayBefore)), waiting);

        applications(Set.of(), Set.of(EX_DATE));
        assertRejected(() -> guard.requireSameSplitBasis(tqqq.strategy(), List.of(dayBefore)), converted);
        assertThatCode(() -> guard.requireSameSplitBasis(tqqq.strategy(), List.of(TRADE_DATE))).doesNotThrowAnyException();
        assertRejected(() -> guard.requireSameSplitBasis(tqqq.strategy(), List.of(TRADE_DATE, dayBefore)), converted);

        applications(Set.of(), Set.of());
        assertThatCode(() -> guard.requireSameSplitBasis(tqqq.strategy(), List.of(dayBefore, TRADE_DATE))).doesNotThrowAnyException();
    }

    @Test
    void 원장_편집_검사는_실패를_숨기지_않는다() {
        doThrow(new IllegalStateException("DB 오류")).when(store).findByTickersSince(any(), any());

        assertRejected(() -> guard.requireNoPending(tqqq.strategy()), "DB 오류");
        assertRejected(() -> guard.requireLedgerEditable(tqqq.strategy()), "DB 오류");
        assertRejected(() -> guard.requireRegistrable(TQQQ), "DB 오류");
        assertRejected(() -> guard.requireSameSplitBasis(tqqq.strategy(), List.of(TRADE_DATE)), "DB 오류");
    }

    // 12월에 등록된 새해 첫 거래일 분할(19일 뒤) — 다음 해 캘린더를 아직 싣지 않았다
    @Test
    void 다음_해_캘린더가_없어도_19일_뒤_분할은_배치와_편집을_막지_않는다() {
        LocalDate today = LocalDate.of(2026, 12, 16);
        doThrow(new IllegalStateException("시장 세션 미적재")).when(calendar).findSession(argThat(date -> date != null && date.getYear() == 2027));
        register(split(TQQQ, today.plusDays(19), StockSplitStatus.DETECTED));
        pending();
        SplitGuard december = guardAt(Instant.parse("2026-12-16T13:30:00Z"), marketData);

        assertThat(december.excludeBlocked(List.of(tqqq, soxl), today.plusDays(1), "개장 배치")).containsExactly(tqqq, soxl);
        assertThatCode(() -> december.requireLedgerEditable(tqqq.strategy())).doesNotThrowAnyException();
        assertThatCode(() -> december.requireRegistrable(TQQQ)).doesNotThrowAnyException();

        verify(store, never()).ensurePending(any(), any());
        verifyNoInteractions(publisher);
    }
}
