package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.domain.model.CorporateSplit;
import com.kista.tradingcore.broker.domain.model.MarketDataApiException;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.trading.adapter.out.persistence.StockSplitStore;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import com.kista.tradingcore.trading.domain.model.SplitApplication;
import com.kista.tradingcore.trading.domain.model.SplitApplicationStatus;
import com.kista.tradingcore.trading.domain.model.SplitRatio;
import com.kista.tradingcore.trading.domain.model.StockSplit;
import com.kista.tradingcore.trading.domain.model.StockSplitSource;
import com.kista.tradingcore.trading.domain.model.StockSplitStatus;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionOperations;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static com.kista.shared.kernel.StrategyTicker.SOXL;
import static com.kista.shared.kernel.StrategyTicker.TQQQ;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

// 분할일은 2026-11-16(월), 첫 거래일(KST)은 11-17. 기본 날짜는 그 전 주 월요일이다
class StockSplitDetectorTest {

    private static final LocalDate EX_DATE = LocalDate.of(2026, 11, 16);
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 9);
    private static final LocalTime MORNING = LocalTime.of(9, 30);
    private static final LocalTime AFTERNOON = LocalTime.of(14, 30);
    private static final LocalTime EVENING = LocalTime.of(19, 30);
    private static final SplitRatio ONE_TO_TWO = new SplitRatio(BigDecimal.ONE, BigDecimal.TWO);

    private final StockSplitStore store = mock(StockSplitStore.class);
    private final MarketDataClient marketData = mock(MarketDataClient.class);
    private final MarketCalendarPort calendar = SplitTimesTest.calendar(Set.of(), Map.of());
    private final SplitGuard guard = mock(SplitGuard.class);
    private final StockSplitService splitService = mock(StockSplitService.class);
    private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);

    private final List<StockSplit> rows = new ArrayList<>(); // 저장소의 분할 행
    private final List<CorporateSplit> announced = new ArrayList<>();

    @BeforeEach
    void setUp() {
        when(store.findByTickersSince(any(), any())).thenAnswer(call -> rows.stream()
                .filter(s -> call.<Collection<StrategyTicker>>getArgument(0).contains(s.ticker()) && !s.exDate().isBefore(call.getArgument(1)))
                .sorted(Comparator.comparing(StockSplit::exDate)).toList());
        when(store.lockForUpdate(any())).thenAnswer(call -> rows.stream().filter(s -> s.id().equals(call.getArgument(0))).findFirst());
        when(store.insertIfAbsent(any())).thenAnswer(call -> {
            StockSplit split = call.getArgument(0);
            if (rows.stream().anyMatch(s -> s.ticker() == split.ticker() && s.exDate().equals(split.exDate()))) return false;
            return rows.add(split);
        });
        when(store.save(any())).thenAnswer(call -> {
            StockSplit split = call.getArgument(0);
            rows.replaceAll(s -> s.id().equals(split.id()) ? split : s);
            return split;
        });
        when(marketData.corporateSplits(any(), any(), any())).thenAnswer(call -> announced.stream()
                .filter(a -> call.<Collection<StrategyTicker>>getArgument(0).contains(a.ticker())).toList());
        when(guard.countUnapplied(any())).thenReturn(3);
    }

    private StockSplitDetector at(LocalDate date, LocalTime time) {
        return new StockSplitDetector(store, marketData, calendar, new SplitTimes(calendar), guard, splitService,
                TransactionOperations.withoutTransaction(), publisher, Clock.fixed(date.atTime(time).atZone(TimeZones.KST).toInstant(), TimeZones.NY));
    }

    private void detect() {
        at(TODAY, AFTERNOON).detect(TODAY);
    }

    private void announce(String id, StrategyTicker ticker, LocalDate exDate, String from, String to) {
        announced.add(new CorporateSplit(id, ticker, exDate, new BigDecimal(from), new BigDecimal(to)));
    }

    private StockSplit stored(LocalDate exDate, SplitRatio ratio, StockSplitSource source, String externalId, StockSplitStatus status) {
        StockSplit split = new StockSplit(UUID.randomUUID(), TQQQ, exDate, ratio, source, externalId, status);
        rows.add(split);
        return split;
    }

    private StockSplit storedAnnouncement() {
        return stored(EX_DATE, ONE_TO_TWO, StockSplitSource.CORPORATE_ACTION, "ca-1", StockSplitStatus.DETECTED);
    }

    private void applied(StockSplit split) {
        when(store.findApplications(split.id())).thenReturn(List.of(new SplitApplication(UUID.randomUUID(), UUID.randomUUID(), split.id(),
                UUID.randomUUID(), null, null, SplitApplicationStatus.APPLIED, null, null, null, null)));
    }

    private List<String> alerts() {
        ArgumentCaptor<Object> events = ArgumentCaptor.forClass(Object.class);
        verify(publisher, atLeast(0)).publishEvent(events.capture());
        return events.getAllValues().stream().map(e -> ((TradingErrorEvent) e).message()).toList();
    }

    // ── 새 공시 ──

    @Test
    void 새_공시를_저장하고_종목_비율_분할일_대상_전략수를_알린다() {
        announce("ca-1", TQQQ, EX_DATE, "1.0", "2.00");

        detect();

        assertThat(rows).singleElement().satisfies(s -> {
            assertThat(s.ticker()).isEqualTo(TQQQ);
            assertThat(s.exDate()).isEqualTo(EX_DATE);
            assertThat(s.ratio()).isEqualTo(ONE_TO_TWO);
            assertThat(s.source()).isEqualTo(StockSplitSource.CORPORATE_ACTION);
            assertThat(s.externalId()).isEqualTo("ca-1");
            assertThat(s.status()).isEqualTo(StockSplitStatus.DETECTED);
        });
        assertThat(alerts()).singleElement().asString().contains("TQQQ", "2026-11-16", "1:2", "대상 전략 3개", "반영하세요");
        verify(guard).refreshPrices(Set.of(TQQQ));
    }

    @Test
    void 전략_종목_전체를_여유_있게_한_번에_조회한다() {
        detect();

        verify(marketData, times(1)).corporateSplits(argThat(t -> t.size() == StrategyTicker.values().length),
                eq(LocalDate.of(2026, 10, 23)), eq(LocalDate.of(2027, 1, 15)));
    }

    @Test
    void 분할일이_열흘_전부터_60일_뒤까지인_공시만_등록한다() {
        announce("early", TQQQ, TODAY.minusDays(11), "1", "2");
        announce("late", SOXL, TODAY.plusDays(61), "1", "2");

        detect();

        assertThat(rows).isEmpty();
        assertThat(alerts()).isEmpty();
    }

    @Test
    void 이미_있는_공시는_다시_알리지_않는다() {
        announce("ca-1", TQQQ, EX_DATE, "1", "2");

        detect();
        detect();

        assertThat(rows).hasSize(1);
        assertThat(alerts()).hasSize(1);
        verify(store, never()).save(any());
    }

    @Test
    void 쓸_수_없는_비율은_미정으로_저장하고_알린다() {
        announce("ca-1", TQQQ, EX_DATE, "1", "1");
        announce("ca-2", SOXL, EX_DATE, "1", "0.33333");

        detect();

        assertThat(rows).hasSize(2).allMatch(s -> s.ratio() == null);
        assertThat(alerts()).hasSize(2).allMatch(m -> m.contains("미정") && m.contains("확정하세요"));
    }

    @Test
    void 휴장일_공시는_저장하지_않고_알리며_나머지는_처리한다() {
        announce("ca-1", TQQQ, LocalDate.of(2026, 11, 15), "1", "2"); // 일요일
        announce("ca-2", SOXL, EX_DATE, "1", "2");

        detect();
        assertThat(alerts()).singleElement().asString().contains("SOXL");
        at(TODAY, MORNING).detect(TODAY);

        assertThat(rows).extracting(StockSplit::ticker).containsExactly(SOXL);
        assertThat(alerts()).hasSize(2).anyMatch(m -> m.contains("TQQQ") && m.contains("휴장일"));
    }

    @Test
    void 캘린더가_없는_해의_공시도_등록한다() {
        LocalDate exDate = LocalDate.of(2027, 1, 4);
        when(calendar.isCalendarMissing(exDate.plusDays(1))).thenReturn(true);
        when(calendar.findSession(exDate.plusDays(1))).thenThrow(new IllegalStateException("캘린더 없음"));
        announce("ca-1", TQQQ, exDate, "1", "2");

        detect();

        assertThat(rows).hasSize(1);
        assertThat(alerts()).singleElement().asString().contains("[주식분할 공시]");
    }

    @Test
    void 대상_수를_못_세도_새_공시는_알린다() {
        when(guard.countUnapplied(any())).thenThrow(new IllegalStateException("db down"));
        announce("ca-1", TQQQ, EX_DATE, "1", "2");

        detect();

        assertThat(alerts()).singleElement().asString().contains("[주식분할 공시]", "TQQQ");
    }

    // ── 있던 분할 ──

    @Test
    void 날짜가_바뀐_공시는_환산_전이면_고치고_PENDING을_다시_만든다() {
        StockSplit before = storedAnnouncement();
        announce("ca-1", TQQQ, EX_DATE.plusDays(1), "1", "3");

        detect();

        StockSplit after = new StockSplit(before.id(), TQQQ, EX_DATE.plusDays(1), new SplitRatio(BigDecimal.ONE, new BigDecimal("3")),
                StockSplitSource.CORPORATE_ACTION, "ca-1", StockSplitStatus.DETECTED);
        assertThat(rows).containsExactly(after);
        // 잠근 뒤 고치고, 옛 날짜의 대기 기록을 지우고, 새 기록은 발효 뒤 검사가 만든다
        var order = inOrder(store);
        order.verify(store).lockForUpdate(before.id());
        order.verify(store).save(after);
        order.verify(store).deletePending(before.id());
        verify(guard, never()).ensurePending(any());
        assertThat(alerts()).singleElement().asString().contains("2026-11-16", "2026-11-17", "1:2", "1:3");
        verify(guard).refreshPrices(Set.of(TQQQ));

        at(EX_DATE.plusDays(1), AFTERNOON).detect(EX_DATE.plusDays(1));
        verify(guard).ensurePending(after);
    }

    @Test
    void 비율만_바뀌면_대기_기록은_그대로_둔다() {
        storedAnnouncement();
        announce("ca-1", TQQQ, EX_DATE, "1", "3");

        detect();

        assertThat(rows).singleElement().satisfies(s -> assertThat(s.ratio().to()).isEqualByComparingTo("3"));
        verify(store, never()).deletePending(any());
    }

    @Test
    void 환산한_전략이_있으면_고치지_않고_알린다() {
        StockSplit before = storedAnnouncement();
        applied(before);
        announce("ca-1", TQQQ, EX_DATE.plusDays(1), "1", "3");

        detect();
        assertThat(alerts()).isEmpty();
        at(TODAY, MORNING).detect(TODAY);

        assertThat(rows).containsExactly(before);
        verify(store, never()).save(any());
        verify(store, never()).deletePending(any());
        assertThat(alerts()).singleElement().asString().contains("이미 반영한 전략", "2026-11-17", "1:3");
    }

    @ParameterizedTest
    @EnumSource(value = StockSplitSource.class, names = {"PRICE_CHECK", "BROKER_PRICE"})
    void 가격으로_감지한_분할이_10개_세션_안에_있으면_공시의_날짜와_비율로_고친다(StockSplitSource source) {
        StockSplit before = stored(EX_DATE.plusDays(3), null, source, null, StockSplitStatus.DETECTED);
        announce("ca-1", TQQQ, EX_DATE, "1", "2");

        detect();

        assertThat(rows).containsExactly(new StockSplit(before.id(), TQQQ, EX_DATE, ONE_TO_TWO,
                StockSplitSource.CORPORATE_ACTION, "ca-1", StockSplitStatus.DETECTED));
        verify(store, never()).insertIfAbsent(any());
        verify(store).deletePending(before.id());
        assertThat(alerts()).hasSize(1);
    }

    @Test
    void 가격으로_감지한_분할도_환산한_전략이_있으면_고치지_않고_알린다() {
        StockSplit before = stored(EX_DATE.plusDays(3), null, StockSplitSource.PRICE_CHECK, null, StockSplitStatus.DETECTED);
        applied(before);
        announce("ca-1", TQQQ, EX_DATE, "1", "2");

        at(TODAY, MORNING).detect(TODAY);

        assertThat(rows).containsExactly(before);
        assertThat(alerts()).singleElement().asString().contains("이미 반영한 전략");
    }

    @Test
    void 가격으로_감지한_분할이_10개_세션보다_멀면_따로_등록한다() {
        stored(EX_DATE.minusDays(20), null, StockSplitSource.PRICE_CHECK, null, StockSplitStatus.DETECTED);
        announce("ca-1", TQQQ, EX_DATE, "1", "2");

        detect();

        assertThat(rows).hasSize(2);
    }

    @ParameterizedTest
    @ValueSource(strings = {"ca-1", ""}) // 공시를 확정한 행, 직접 등록한 행
    void 관리자가_등록한_분할은_덮어쓰지_않는다(String externalId) {
        StockSplit admin = stored(EX_DATE, ONE_TO_TWO, StockSplitSource.ADMIN, externalId.isEmpty() ? null : externalId, StockSplitStatus.DETECTED);
        announce("ca-1", TQQQ, EX_DATE, "1", "3");

        detect();

        assertThat(rows).containsExactly(admin);
        verify(store, never()).save(any());
        assertThat(alerts()).isEmpty();
    }

    @Test
    void 읽은_뒤_관리자가_확정했으면_잠근_행을_보고_덮어쓰지_않는다() {
        StockSplit before = storedAnnouncement();
        announce("ca-1", TQQQ, EX_DATE, "1", "3");
        when(store.lockForUpdate(before.id())).thenReturn(Optional.of(new StockSplit(before.id(), TQQQ, EX_DATE, ONE_TO_TWO,
                StockSplitSource.ADMIN, "ca-1", StockSplitStatus.DETECTED)));

        detect();

        verify(store, never()).save(any());
    }

    @ParameterizedTest
    @CsvSource({"1, 2", "0, 3", "3, 2"}) // 분할일 차이, 공시 비율
    void 관리자_분할이_10개_세션_안에_있으면_다른_공시는_알리기만_한다(int days, String to) {
        StockSplit admin = stored(EX_DATE, ONE_TO_TWO, StockSplitSource.ADMIN, null, StockSplitStatus.DETECTED);
        announce("ca-1", TQQQ, EX_DATE.plusDays(days), "1", to);

        detect();
        assertThat(alerts()).isEmpty(); // 저장하지 않는 알림은 09:30에만
        at(TODAY, MORNING).detect(TODAY);

        assertThat(rows).containsExactly(admin);
        verify(store, never()).save(any());
        assertThat(alerts()).singleElement().asString().contains("관리자", "2026-11-16", EX_DATE.plusDays(days).toString(), "1:" + to);
    }

    @Test
    void 관리자_분할과_같은_공시는_조용히_넘어간다() {
        StockSplit admin = stored(EX_DATE, ONE_TO_TWO, StockSplitSource.ADMIN, null, StockSplitStatus.DETECTED);
        announce("ca-1", TQQQ, EX_DATE, "1", "2");

        at(TODAY, MORNING).detect(TODAY);

        assertThat(rows).containsExactly(admin);
        assertThat(alerts()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"ca-1, 0, 2", "ca-2, 0, 2"}) // 같은 ID, 새 ID
    void 해제한_분할과_같은_공시는_조용히_넘어간다(String id, int days, String to) {
        StockSplit dismissed = stored(EX_DATE, ONE_TO_TWO, StockSplitSource.CORPORATE_ACTION, "ca-1", StockSplitStatus.DISMISSED);
        announce(id, TQQQ, EX_DATE.plusDays(days), "1", to);

        at(TODAY, MORNING).detect(TODAY);

        assertThat(rows).containsExactly(dismissed);
        verify(store, never()).save(any());
        assertThat(alerts()).isEmpty();
    }

    @ParameterizedTest
    @CsvSource({"ca-1, 30, 2", "ca-2, 0, 3", "ca-2, 2, 2"}) // ID, 분할일, 가까운 날짜로 찾은 경우
    void 해제한_분할과_다른_공시는_행을_고치지_않고_09시30분에_알린다(String id, int days, String to) {
        StockSplit dismissed = stored(EX_DATE, ONE_TO_TWO, StockSplitSource.CORPORATE_ACTION, "ca-1", StockSplitStatus.DISMISSED);
        announce(id, TQQQ, EX_DATE.plusDays(days), "1", to);

        detect();
        assertThat(alerts()).isEmpty();
        at(TODAY, MORNING).detect(TODAY);

        assertThat(rows).containsExactly(dismissed);
        verify(store, never()).save(any());
        verify(guard, never()).ensurePending(any());
        assertThat(alerts()).singleElement().asString().contains("해제한 분할", "실제 분할이면");
    }

    @Test
    void 가격_감지를_해제한_날의_공시는_행을_고치지_않고_이틀_안이면_실행마다_알린다() {
        StockSplit dismissed = stored(EX_DATE, null, StockSplitSource.BROKER_PRICE, null, StockSplitStatus.DISMISSED);
        announce("ca-1", TQQQ, EX_DATE, "1", "2");

        at(EX_DATE.minusDays(3), AFTERNOON).detect(EX_DATE.minusDays(3));
        assertThat(alerts()).isEmpty();
        at(EX_DATE.minusDays(2), AFTERNOON).detect(EX_DATE.minusDays(2));
        assertThat(alerts()).hasSize(1);
        at(EX_DATE, EVENING).detect(EX_DATE);
        assertThat(alerts()).hasSize(2);

        assertThat(rows).containsExactly(dismissed);
        verify(store, never()).save(any());
    }

    @ParameterizedTest
    @CsvSource({"2026-11-16, 2026-11-17, 1", "2026-11-13, 2026-11-16, 1", "2026-11-16, 2026-11-20, 1", "2026-11-16, 2026-11-21, 0"}) // 다음 날, 금요일 분할을 월요일에, 나흘 뒤, 닷새 뒤
    void 분할일이_나흘_전까지인_해제_분할의_공시는_저녁에도_알린다(LocalDate exDate, LocalDate today, int expected) {
        stored(exDate, null, StockSplitSource.BROKER_PRICE, null, StockSplitStatus.DISMISSED);
        announce("ca-1", TQQQ, exDate, "1", "2");

        at(today, EVENING).detect(today);
        assertThat(alerts()).hasSize(expected).allMatch(m -> m.contains("해제한 분할"));
        at(today, MORNING).detect(today);
        assertThat(alerts()).hasSize(expected + 1);
    }

    @ParameterizedTest
    @EnumSource(StockSplitStatus.class)
    void 표기만_다른_같은_비율은_다르다고_보지_않는다(StockSplitStatus status) {
        stored(EX_DATE, new SplitRatio(new BigDecimal("2"), new BigDecimal("3")), StockSplitSource.ADMIN, null, status);
        announce("ca-1", TQQQ, EX_DATE, "1", "1.5");

        at(TODAY, MORNING).detect(TODAY);

        assertThat(alerts()).isEmpty();
        verify(store, never()).save(any());
    }

    @Test
    void 비율_미정으로_해제했는데_공시_비율도_쓸_수_없으면_알린다() {
        StockSplit dismissed = stored(EX_DATE, null, StockSplitSource.BROKER_PRICE, null, StockSplitStatus.DISMISSED);
        announce("ca-1", TQQQ, EX_DATE, "1", "1");

        at(TODAY, MORNING).detect(TODAY);

        assertThat(alerts()).singleElement().asString().contains("해제한 분할");
        assertThat(rows).containsExactly(dismissed);
    }

    // ── 발효한 분할 ──

    @ParameterizedTest
    @EnumSource(value = StockSplitSource.class, names = {"PRICE_CHECK", "BROKER_PRICE", "CORPORATE_ACTION"})
    void 이미_발효한_분할은_아직_발효하지_않은_공시_날짜로_옮기지_않는다(StockSplitSource source) {
        StockSplit blocking = stored(EX_DATE, null, source, source == StockSplitSource.CORPORATE_ACTION ? "ca-1" : null, StockSplitStatus.DETECTED);
        announce("ca-1", TQQQ, EX_DATE.plusDays(3), "1", "2");

        at(EX_DATE, AFTERNOON).detect(EX_DATE);

        assertThat(rows).containsExactly(blocking);
        verify(store, never()).save(any());
        verify(store, never()).deletePending(any()); // 대기 기록이 남아 계속 막는다
        verify(guard).ensurePending(blocking);
        assertThat(alerts()).singleElement().asString().contains("날짜 확인 필요", "2026-11-19");
        at(EX_DATE, EVENING).detect(EX_DATE);
        assertThat(alerts()).filteredOn(m -> m.contains("날짜 확인 필요")).hasSize(2); // 실행마다
    }

    @ParameterizedTest
    @ValueSource(ints = {-3, 0, 1}) // 앞선 날, 같은 날, 역시 발효한 다음 날
    void 발효한_가격_감지_분할도_이미_발효한_공시_날짜로는_옮긴다(int days) {
        stored(EX_DATE, null, StockSplitSource.PRICE_CHECK, null, StockSplitStatus.DETECTED);
        announce("ca-1", TQQQ, EX_DATE.plusDays(days), "1", "2");
        LocalDate later = EX_DATE.plusDays(2);

        at(later, AFTERNOON).detect(later);

        assertThat(rows).singleElement().satisfies(s -> {
            assertThat(s.exDate()).isEqualTo(EX_DATE.plusDays(days));
            assertThat(s.ratio()).isEqualTo(ONE_TO_TWO);
        });
    }

    // ── 공시 ID ──

    @Test
    void 값이_같고_ID만_바뀌었으면_새_ID를_저장하고_알리지_않는다() {
        StockSplit before = storedAnnouncement();
        announce("ca-2", TQQQ, EX_DATE, "1", "2");

        at(TODAY, MORNING).detect(TODAY);

        assertThat(rows).singleElement().satisfies(s -> {
            assertThat(s.id()).isEqualTo(before.id());
            assertThat(s.externalId()).isEqualTo("ca-2");
        });
        assertThat(alerts()).isEmpty();
    }

    @Test
    void 저장한_ID가_응답에_없으면_같은_날의_새_공시로_고친다() {
        storedAnnouncement();
        announce("ca-2", TQQQ, EX_DATE, "1", "3");

        detect();

        assertThat(rows).singleElement().satisfies(s -> {
            assertThat(s.externalId()).isEqualTo("ca-2");
            assertThat(s.ratio().to()).isEqualByComparingTo("3");
        });
        assertThat(alerts()).hasSize(1);
    }

    @ParameterizedTest
    @CsvSource({"ca-1, ca-2, 3", "ca-2, ca-1, 3", "ca-1, ca-1, 3", "ca-1, ca-2, 2"}) // 응답 순서, 같은 ID의 다른 값, 값이 같은 다른 ID
    void 저장한_공시가_응답에_있으면_다른_공시로_덮지_않는다(String first, String second, String otherTo) {
        StockSplit before = storedAnnouncement();
        boolean storedFirst = first.equals("ca-1");
        announce(first, TQQQ, EX_DATE, "1", storedFirst ? "2" : otherTo);
        announce(second, TQQQ, EX_DATE, "1", storedFirst ? otherTo : "2");

        at(TODAY, MORNING).detect(TODAY);
        detect();
        detect();

        assertThat(rows).containsExactly(before);
        verify(store, never()).save(any());
        if (otherTo.equals("2")) assertThat(alerts()).isEmpty();
        else assertThat(alerts()).singleElement().asString().contains("공시 충돌", "1:3");
    }

    @Test
    void 가까운_날짜의_캘린더가_없어도_새_공시를_등록한다() {
        LocalDate exDate = LocalDate.of(2027, 1, 4);
        LocalDate old = LocalDate.of(2026, 12, 15);
        when(calendar.isCalendarMissing(argThat(date -> date != null && date.getYear() == 2027))).thenReturn(true);
        doThrow(new IllegalStateException("캘린더 없음")).when(calendar).findSession(argThat(date -> date != null && date.getYear() == 2027));
        stored(old, null, StockSplitSource.PRICE_CHECK, null, StockSplitStatus.DETECTED);
        announce("ca-1", TQQQ, exDate, "1", "2");

        at(LocalDate.of(2026, 12, 14), AFTERNOON).detect(LocalDate.of(2026, 12, 14));

        assertThat(rows).extracting(StockSplit::exDate).containsExactly(old, exDate);
    }

    @Test
    void 바뀐_날짜에_다른_분할이_있으면_고치지_않고_알린다() {
        StockSplit before = storedAnnouncement();
        StockSplit other = stored(EX_DATE.plusDays(1), null, StockSplitSource.PRICE_CHECK, null, StockSplitStatus.DETECTED);
        announce("ca-1", TQQQ, EX_DATE.plusDays(1), "1", "2");

        at(TODAY, MORNING).detect(TODAY);

        assertThat(rows).containsExactly(before, other);
        assertThat(alerts()).singleElement().asString().contains("다른 분할이 이미 있습니다", "해제하세요");
    }

    // ── 사라짐·조회 실패 ──

    @Test
    void 예정에서_사라지면_알리기만_한다() {
        StockSplit before = storedAnnouncement();

        at(TODAY, MORNING).detect(TODAY);
        at(TODAY, AFTERNOON).detect(TODAY);
        at(TODAY, EVENING).detect(TODAY);

        assertThat(rows).containsExactly(before);
        assertThat(alerts()).singleElement().asString().contains("사라짐", "TQQQ", "해제하세요"); // 하루 한 번
    }

    @Test
    void 공시_ID만_바뀌었거나_관리자가_정한_분할이면_사라졌다고_알리지_않는다() {
        storedAnnouncement();
        stored(EX_DATE.plusDays(28), ONE_TO_TWO, StockSplitSource.ADMIN, "ca-9", StockSplitStatus.DETECTED);
        announce("ca-2", TQQQ, EX_DATE, "1", "2");

        at(TODAY, MORNING).detect(TODAY);

        assertThat(alerts()).isEmpty();
    }

    @Test
    void 공시_조회가_실패하면_알리고_가격_검사는_계속한다() {
        storedAnnouncement();
        when(marketData.corporateSplits(any(), any(), any())).thenThrow(new MarketDataApiException("시세 조회에 실패했습니다.", null));

        at(TODAY, MORNING).detect(TODAY);
        assertThat(alerts()).singleElement().asString().contains("공시 조회 실패", "시세 조회에 실패했습니다."); // 사라졌다고 보지 않는다

        at(TODAY, EVENING).detect(TODAY);
        verify(guard).refreshPrices(Set.of(StrategyTicker.values()));
    }

    @Test
    void 한_종목의_공시가_깨져도_다른_종목은_처리한다() {
        announce("ca-2", SOXL, EX_DATE, "1", "2");
        doThrow(new MarketDataApiException("TQQQ 분할 공시 형식이 올바르지 않습니다.", null))
                .when(marketData).corporateSplits(argThat(t -> t.contains(TQQQ)), any(), any());

        detect();

        assertThat(rows).extracting(StockSplit::ticker).containsExactly(SOXL);
        assertThat(alerts()).anyMatch(m -> m.contains("공시 조회 실패") && m.contains("TQQQ") && !m.contains("SOXL"));
    }

    // ── 재알림 ──

    @Test
    void 분할일_전날과_당일_19시30분에_PENDING이_남아_있으면_다시_알린다() {
        storedAnnouncement();
        announce("ca-1", TQQQ, EX_DATE, "1", "2");

        at(EX_DATE.minusDays(2), EVENING).detect(EX_DATE.minusDays(2));
        at(EX_DATE.minusDays(1), AFTERNOON).detect(EX_DATE.minusDays(1));
        at(EX_DATE.plusDays(1), EVENING).detect(EX_DATE.plusDays(1));
        assertThat(alerts()).isEmpty();

        at(EX_DATE.minusDays(1), EVENING).detect(EX_DATE.minusDays(1));
        assertThat(alerts()).singleElement().asString().contains("내일", "3개");
        at(EX_DATE, EVENING).detect(EX_DATE);
        assertThat(alerts()).hasSize(2).last().asString().contains("오늘", "3개");
    }

    @Test
    void 모두_반영했으면_다시_알리지_않는다() {
        storedAnnouncement();
        announce("ca-1", TQQQ, EX_DATE, "1", "2");
        when(guard.countUnapplied(any())).thenReturn(0);

        at(EX_DATE, EVENING).detect(EX_DATE);

        assertThat(alerts()).isEmpty();
    }

    @Test
    void 비율_미정이면_대상이_없어도_전날_저녁에_알린다() {
        stored(EX_DATE, null, StockSplitSource.PRICE_CHECK, null, StockSplitStatus.DETECTED);
        when(guard.countUnapplied(any())).thenReturn(0);

        at(EX_DATE.minusDays(1), EVENING).detect(EX_DATE.minusDays(1));

        assertThat(alerts()).singleElement().asString().contains("비율 미정", "확정");
    }

    // ── 보유수량 관찰 ──

    @Test
    void 분할일부터_5번째_거래일까지_점검마다_보유수량을_남긴다() {
        StockSplit split = storedAnnouncement();
        announce("ca-1", TQQQ, EX_DATE, "1", "2");
        List<LocalDate> observed = new ArrayList<>();

        for (LocalDate date = EX_DATE.minusDays(1); date.isBefore(EX_DATE.plusDays(12)); date = date.plusDays(1)) {
            clearInvocations(splitService);
            for (LocalTime time : List.of(MORNING, AFTERNOON, EVENING)) at(date, time).detect(date);
            int runs = mockingDetails(splitService).getInvocations().size();
            assertThat(runs).isIn(0, 3);
            if (runs == 3) {
                verify(splitService, times(3)).logBrokerHoldings(split);
                observed.add(date);
            }
        }

        // 분할일 11-16(월) 당일과 KST 거래일 11-17(화)~11-21(토)
        assertThat(observed).containsExactlyElementsOf(EX_DATE.datesUntil(EX_DATE.plusDays(6)).toList());
    }

    @Test
    void 해제한_분할과_최근_분할이_없는_날은_보유수량을_읽지_않는다() {
        stored(EX_DATE, ONE_TO_TWO, StockSplitSource.CORPORATE_ACTION, "ca-1", StockSplitStatus.DISMISSED);

        at(EX_DATE, EVENING).detect(EX_DATE);

        verifyNoInteractions(splitService);
    }

    // ── 단계 격리 ──

    @Test
    void 한_종목의_한_단계가_실패해도_다른_단계와_종목은_계속한다() {
        StockSplit broken = storedAnnouncement();
        StockSplit other = new StockSplit(UUID.randomUUID(), SOXL, EX_DATE, ONE_TO_TWO, StockSplitSource.CORPORATE_ACTION, "ca-2", StockSplitStatus.DETECTED);
        rows.add(other);
        announce("ca-1", TQQQ, EX_DATE, "1", "2");
        announce("ca-2", SOXL, EX_DATE, "1", "2");
        doThrow(new IllegalStateException("db down")).when(guard).ensurePending(broken);

        at(EX_DATE, EVENING).detect(EX_DATE);

        verify(guard).ensurePending(other);
        assertThat(alerts()).filteredOn(m -> m.contains("[주식분할 반영 대기]")).hasSize(2);
        verify(splitService).logBrokerHoldings(broken);
        verify(splitService).logBrokerHoldings(other);
    }
}
