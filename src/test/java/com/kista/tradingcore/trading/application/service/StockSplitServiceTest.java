package com.kista.tradingcore.trading.application.service;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.account.domain.model.Account;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClientFixture;
import com.kista.tradingcore.broker.application.port.output.PortfolioPort;
import com.kista.tradingcore.broker.domain.model.PresentBalanceResult;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.privacy.application.port.output.PrivacyTradePort;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StockSplitStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.adapter.out.persistence.TradingBatchRunStore;
import com.kista.tradingcore.trading.application.event.StrategyCapitalChangedEvent;
import com.kista.tradingcore.trading.application.service.support.TradingBatchGuard;
import com.kista.tradingcore.trading.domain.model.ApplySplitCommand;
import com.kista.tradingcore.trading.domain.model.ConfirmSplitCommand;
import com.kista.tradingcore.trading.domain.model.CycleCapitalEvent;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.tradingcore.trading.domain.model.RegisterSplitCommand;
import com.kista.tradingcore.trading.domain.model.SplitApplication;
import com.kista.tradingcore.trading.domain.model.SplitApplicationStatus;
import com.kista.tradingcore.trading.domain.model.SplitApplicationView;
import com.kista.tradingcore.trading.domain.model.SplitRatio;
import com.kista.tradingcore.trading.domain.model.SplitValues;
import com.kista.tradingcore.trading.domain.model.StockSplit;
import com.kista.tradingcore.trading.domain.model.StockSplitSource;
import com.kista.tradingcore.trading.domain.model.StockSplitStatus;
import com.kista.tradingcore.trading.domain.model.StockSplitSummary;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.tradingcore.trading.domain.model.TradingBatchJob;
import com.kista.tradingcore.trading.domain.model.TradingBatchPhase;
import com.kista.tradingcore.trading.domain.model.UnreportedDay;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.support.TransactionOperations;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.kista.shared.kernel.StrategyTicker.SOXL;
import static com.kista.shared.kernel.StrategyTicker.TQQQ;
import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static com.kista.tradingcore.support.TradingFixtures.anAccount;
import static com.kista.tradingcore.support.TradingFixtures.anOrder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

// 분할일은 2026-11-16(월), 그 세션의 KST 거래일은 11-17, 직전 거래일은 11-14(금요일 세션). 기본 시각은 발효 뒤 분할일 개장 전이다
@Execution(ExecutionMode.SAME_THREAD) // 로거에 붙인 appender에 다른 테스트의 로그가 섞이지 않게 한다
class StockSplitServiceTest {

    private static final LocalDate EX_DATE = LocalDate.of(2026, 11, 16);
    private static final LocalDate LAST_OLD_DAY = LocalDate.of(2026, 11, 14);   // 분할 전 마지막 거래일
    private static final LocalDate FIRST_NEW_DAY = LocalDate.of(2026, 11, 17);  // 분할 첫 거래일
    private static final Instant BEFORE_OPEN = Instant.parse("2026-11-16T13:30:00Z");
    private static final Instant JUST_EFFECTIVE = Instant.parse("2026-11-13T21:00:00Z"); // 금요일 마감 — KST 11-14 06:00
    private static final Instant AFTER_EX_CLOSE = Instant.parse("2026-11-16T21:30:00Z");
    private static final SplitRatio ONE_TO_TWO = new SplitRatio(BigDecimal.ONE, BigDecimal.TWO);
    private static final UUID ADMIN = UUID.randomUUID();

    private final StockSplitStore splitStore = mock(StockSplitStore.class);
    private final StrategyStore strategyStore = mock(StrategyStore.class);
    private final StrategyCycleStore cycleStore = mock(StrategyCycleStore.class);
    private final CyclePositionStore positionStore = mock(CyclePositionStore.class);
    private final OrderStore orderStore = mock(OrderStore.class);
    private final TradingBatchRunStore batchRunStore = mock(TradingBatchRunStore.class);
    private final AccountPort accountPort = mock(AccountPort.class);
    private final PortfolioPort portfolioPort = mock(PortfolioPort.class);
    private final MarketCalendarPort calendar = SplitTimesTest.calendar(Set.of(), Map.of());
    private final SplitTimes times = new SplitTimes(calendar);
    private final SplitGuard splitGuard = mock(SplitGuard.class);
    private final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);

    private final Account account = anAccount().build();
    private Strategy strategy = aStrategy().accountId(account.id()).ticker(TQQQ).build();
    private StrategyCycle cycle = aStrategyCycle().strategyId(strategy.id()).build();
    private StockSplit split;
    private SplitApplication application;
    private final List<StockSplit> others = new ArrayList<>(); // 같은 저장소의 다른 분할
    private final List<CyclePosition> positions = new ArrayList<>(); // 원장 행 — 마지막이 최신

    @BeforeEach
    void setUp() {
        givenSplit(EX_DATE, ONE_TO_TWO, StockSplitStatus.DETECTED);
        application = pending();
        ledger("117", "100.01", "110.00");

        when(splitStore.findById(any())).thenAnswer(call -> Optional.of(split).filter(s -> s.id().equals(call.getArgument(0))));
        when(splitStore.lockForUpdate(any())).thenAnswer(call -> splitStore.findById(call.getArgument(0)));
        when(splitStore.findByTickersSince(any(), any())).thenAnswer(call -> {
            List<StockSplit> all = new ArrayList<>(others);
            all.add(split);
            Collection<?> tickers = call.getArgument(0);
            return all.stream().filter(s -> tickers.contains(s.ticker()) && !s.exDate().isBefore(call.getArgument(1)))
                    .sorted(java.util.Comparator.comparing(StockSplit::exDate)).toList();
        });
        when(splitStore.save(any(), any())).thenAnswer(call -> split = call.getArgument(0));
        when(splitStore.findApplication(any(), any())).thenAnswer(call ->
                Optional.of(application).filter(a -> a.strategyId().equals(call.getArgument(1))));
        when(splitStore.findApplications(any())).thenAnswer(_ -> List.of(application));
        when(splitStore.markApplied(any())).thenAnswer(call -> {
            application = call.getArgument(0);
            return true;
        });
        when(splitStore.recordCashInLieu(any(), any())).thenAnswer(call -> {
            application = applied(application.before(), application.applied(), call.getArgument(1));
            return true;
        });
        when(strategyStore.findByIdOrThrow(any())).thenAnswer(_ -> strategy);
        when(strategyStore.findAllByIds(anyCollection())).thenAnswer(_ -> Map.of(strategy.id(), strategy));
        when(accountPort.findByIdOrThrow(account.id())).thenReturn(account);
        when(accountPort.findById(account.id())).thenReturn(Optional.of(account));
        when(cycleStore.findLatestByStrategyId(any())).thenAnswer(_ -> Optional.of(cycle));
        when(positionStore.findLatestOne(any())).thenAnswer(_ -> positions.isEmpty() ? Optional.empty() : Optional.of(positions.getLast()));
        when(positionStore.save(any())).thenAnswer(call -> {
            CyclePosition p = call.getArgument(0);
            CyclePosition saved = aCyclePosition().strategyCycleId(p.strategyCycleId()).deposit(p.deposit()).holdings(p.holdings())
                    .avgPrice(p.avgPrice()).closingPrice(p.closingPrice()).createdAt(BEFORE_OPEN).build();
            positions.add(saved);
            return saved;
        });
    }

    private void givenSplit(LocalDate exDate, SplitRatio ratio, StockSplitStatus status) {
        split = new StockSplit(split == null ? UUID.randomUUID() : split.id(), TQQQ, exDate, ratio, StockSplitSource.CORPORATE_ACTION, "ca-1", status);
    }

    private SplitApplication pending() {
        return new SplitApplication(UUID.randomUUID(), strategy.id(), split.id(), null, null, null, SplitApplicationStatus.PENDING, null, null, null, null);
    }

    private SplitApplication applied(SplitValues before, SplitValues after, BigDecimal cash) {
        return new SplitApplication(application.id(), strategy.id(), split.id(), cycle.id(), UUID.randomUUID(), cash,
                SplitApplicationStatus.APPLIED, before, after, ADMIN, BEFORE_OPEN);
    }

    private void ledger(String holdings, String avgPrice, String closingPrice) {
        ledger(holdings, avgPrice, closingPrice, Instant.parse("2026-11-13T21:10:00Z"));
    }

    private void ledger(String holdings, String avgPrice, String closingPrice, Instant createdAt) {
        positions.clear();
        positions.add(aCyclePosition().strategyCycleId(cycle.id()).deposit(new BigDecimal("500.00")).holdings(new BigDecimal(holdings))
                .avgPrice(decimal(avgPrice)).closingPrice(decimal(closingPrice)).createdAt(createdAt).build());
    }

    private void strategy(StrategyType type, StrategyStatus status) {
        strategy = aStrategy().id(strategy.id()).accountId(account.id()).ticker(TQQQ).type(type).status(status).build();
    }

    private void openOrder(LocalDate tradeDate, OrderStatus status) {
        Order order = anOrder().strategyCycleId(cycle.id()).tradeDate(tradeDate).status(status).orderLeg("LEG")
                .externalOrderId(status == OrderStatus.PLACED ? "EXT-1" : null).build();
        when(orderStore.findOpenByStrategyId(strategy.id())).thenReturn(List.of(order));
    }

    private void unreported(LocalDate... days) {
        when(batchRunStore.findUnreportedBefore(any())).thenAnswer(call -> List.of(days).stream()
                .filter(day -> day.isBefore(call.getArgument(0))).map(day -> new UnreportedDay(strategy.id(), day)).toList());
    }

    private static BigDecimal decimal(String value) {
        return value == null ? null : new BigDecimal(value);
    }

    private static SplitValues values(String holdings, String avgPrice, String closingPrice) {
        return new SplitValues(new BigDecimal(holdings), decimal(avgPrice), decimal(closingPrice));
    }

    private static ApplySplitCommand command(UUID strategyId, SplitValues before, SplitValues after, String cash, String reason) {
        return new ApplySplitCommand(strategyId, before, List.of(), after.holdings(), after.avgPrice(), after.closingPrice(), decimal(cash), reason);
    }

    // 기본 원장(117주)을 계산값 그대로 반영
    private ApplySplitCommand asComputed(String reason) {
        return command(strategy.id(), values("117", "100.01", "110.00"), values("234", "50.01", "55.00"), null, reason);
    }

    // 화면이 본 닫을 거래일과 사유만 바꾼 같은 요청
    private static ApplySplitCommand with(ApplySplitCommand c, List<LocalDate> closedTradeDates, String reason) {
        return new ApplySplitCommand(c.strategyId(), c.expectedBefore(), closedTradeDates, c.holdings(), c.avgPrice(), c.closingPrice(), c.cashInLieu(), reason);
    }

    private StockSplitService service() {
        return serviceAt(BEFORE_OPEN, splitGuard);
    }

    private StockSplitService serviceAt(Instant now, SplitGuard guard) {
        return new StockSplitService(splitStore, strategyStore, cycleStore, positionStore, orderStore, batchRunStore, accountPort, portfolioPort,
                calendar, times, guard, TransactionOperations.withoutTransaction(), publisher, Clock.fixed(now, TimeZones.KST));
    }

    private void assertNothingWritten() {
        verify(positionStore, never()).save(any());
        verify(splitStore, never()).markApplied(any());
        verify(batchRunStore, never()).markClosedBySplit(any(), any(), any());
        verifyNoInteractions(publisher);
    }

    // 목록의 차단 문구와 반영 거절 문구가 같아야 한다 — 사유를 적어도 막힌다
    private void assertBlocked(StockSplitService service, String message) {
        SplitApplicationView view = service.applications(split.id()).getFirst();
        assertThat(view.blockedReason()).contains(message);
        assertThatThrownBy(() -> service.apply(ADMIN, split.id(), asComputed("확인함")))
                .isInstanceOf(IllegalStateException.class).hasMessage(view.blockedReason());
        assertNothingWritten();
    }

    // 목록의 사유 문구와 거절 문구가 같고, 사유를 적으면 통과한다
    private SplitApplicationView assertNeedsReason(StockSplitService service, ApplySplitCommand withoutReason, String message) {
        SplitApplicationView view = service.applications(split.id()).getFirst();
        assertThat(view.blockedReason()).isNull();
        assertThat(view.reasonRequiredMessage()).contains(message);
        assertThatThrownBy(() -> service.apply(ADMIN, split.id(), with(withoutReason, view.closedTradeDates(), null)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining(view.reasonRequiredMessage());
        assertNothingWritten();
        return service.apply(ADMIN, split.id(), with(withoutReason, view.closedTradeDates(), "증권사 화면에서 확인함"));
    }

    // ── 반영 ──

    @Test
    void 계산값대로_반영하면_행_하나와_APPLIED가_생긴다() {
        SplitApplicationView view = service().apply(ADMIN, split.id(), asComputed(null));

        ArgumentCaptor<CyclePosition> saved = ArgumentCaptor.forClass(CyclePosition.class);
        verify(positionStore).save(saved.capture());
        assertThat(saved.getValue().holdings()).isEqualByComparingTo("234");
        assertThat(saved.getValue().avgPrice()).isEqualByComparingTo("50.01");
        assertThat(saved.getValue().closingPrice()).isEqualByComparingTo("55.00");
        assertThat(saved.getValue().deposit()).isEqualByComparingTo("500.00");
        assertThat(saved.getValue().strategyCycleId()).isEqualTo(cycle.id());
        verify(positionStore, never()).saveInfiniteDetail(any()); // 환산 행은 리버스모드 판정에 끼지 않는다
        verify(publisher).publishEvent(new StrategyCapitalChangedEvent(account.userId()));

        assertThat(application.status()).isEqualTo(SplitApplicationStatus.APPLIED);
        assertThat(application.cyclePositionId()).isEqualTo(positions.getLast().id());
        assertThat(application.strategyCycleId()).isEqualTo(cycle.id());
        assertThat(application.appliedBy()).isEqualTo(ADMIN);
        assertThat(application.appliedAt()).isEqualTo(BEFORE_OPEN);
        assertThat(view.application()).isEqualTo(application);
        assertThat(view.before()).isEqualTo(values("117", "100.01", "110.00"));
        assertThat(view.applied()).isEqualTo(values("234", "50.01", "55.00"));
        assertThat(view.computed()).isNull();
        assertThat(view.blockedReason()).isNull();
        assertThat(view.reasonRequiredMessage()).isNull();
        assertThat(view.closedTradeDates()).isEmpty();
        verifyNoInteractions(portfolioPort); // 트랜잭션 안이라 HTTP를 부르지 않는다
        verify(splitGuard, never()).ensurePending(any()); // 대기 기록은 앞선 트랜잭션에서만 만든다
    }

    @Test
    void 반영은_분할과_사이클을_잠근_뒤에_읽는다() {
        service().apply(ADMIN, split.id(), asComputed(null));

        InOrder order = inOrder(splitStore, cycleStore, positionStore, orderStore);
        order.verify(splitStore).lockForUpdate(split.id());
        order.verify(cycleStore).lockLatestByStrategyId(strategy.id());
        order.verify(splitStore).findApplication(split.id(), strategy.id());
        order.verify(positionStore).findLatestOne(cycle.id());
        order.verify(positionStore).save(any());
        order.verify(splitStore).markApplied(any());
    }

    @Test
    void 끝수_대금을_함께_넣으면_환산_행의_예수금에_더한다() {
        ledger("7", "100.00", "110.00");
        givenSplit(EX_DATE, new SplitRatio(BigDecimal.TWO, BigDecimal.ONE), StockSplitStatus.DETECTED);

        SplitApplicationView view = service().applications(split.id()).getFirst();
        assertThat(view.computed().holdings()).isEqualByComparingTo("3");
        assertThat(view.computed().fraction()).isEqualByComparingTo("0.5");
        service().apply(ADMIN, split.id(), command(strategy.id(), values("7", "100.00", "110.00"), values("3", "200.00", "220.00"), "110.55", null));

        assertThat(positions.getLast().deposit()).isEqualByComparingTo("610.55");
        assertThat(application.cashInLieu()).isEqualByComparingTo("110.55");
    }

    @Test
    void 계산값과_다르면_사유가_필요하다() {
        ApplySplitCommand different = command(strategy.id(), values("117", "100.01", "110.00"), values("233", "50.01", "55.00"), null, " ");
        assertThatThrownBy(() -> service().apply(ADMIN, split.id(), different))
                .isInstanceOf(IllegalStateException.class).hasMessage("계산값과 다르게 반영하려면 사유를 적어야 합니다.");
        assertNothingWritten();

        service().apply(ADMIN, split.id(), command(strategy.id(), values("117", "100.01", "110.00"), values("233", "50.01", "55.00"), null, "증권사 수량에 맞춤"));

        assertThat(positions.getLast().holdings()).isEqualByComparingTo("233");
    }

    @ParameterizedTest
    @CsvSource(value = {"116,100.01,110.00", "117,100.02,110.00", "117,100.01,110.01", "117,100.01,null", "117,null,110.00"}, nullValues = "null")
    void 화면이_본_원장과_최신_원장이_다르면_사유가_있어도_거절한다(String holdings, String avgPrice, String closingPrice) {
        assertThatThrownBy(() -> service().apply(ADMIN, split.id(),
                command(strategy.id(), values(holdings, avgPrice, closingPrice), values("234", "50.01", "55.00"), null, "확인함")))
                .isInstanceOf(IllegalStateException.class).hasMessage("그 사이 원장이 바뀌어 반영하지 않았습니다.");
        assertNothingWritten();
    }

    // 사유는 화면이 보여 준 날짜를 확인하고 적은 것이다 — 그 뒤에 늘거나 준 날짜를 모른 채 닫지 않는다
    @Test
    void 화면이_본_닫을_거래일과_다르면_사유가_있어도_거절한다() {
        LocalDate earlier = LAST_OLD_DAY.minusDays(1);
        unreported(earlier, LAST_OLD_DAY);

        for (List<LocalDate> seen : List.of(List.<LocalDate>of(), List.of(LAST_OLD_DAY), List.of(earlier, LAST_OLD_DAY, FIRST_NEW_DAY))) {
            assertThatThrownBy(() -> service().apply(ADMIN, split.id(), with(asComputed(null), seen, "확인함")))
                    .isInstanceOf(IllegalStateException.class).hasMessage("그 사이 원장이 바뀌어 반영하지 않았습니다.");
        }
        assertThatThrownBy(() -> service().apply(ADMIN, split.id(), with(asComputed(null), null, "확인함")))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("리포트 없이 닫을 거래일 목록을 입력해야 합니다. 없으면 빈 목록이어야 합니다.");
        assertNothingWritten();

        // 순서와 중복은 상관없다
        assertThat(service().apply(ADMIN, split.id(), with(asComputed(null), List.of(LAST_OLD_DAY, earlier, earlier), "확인함")).closedTradeDates())
                .containsExactly(earlier, LAST_OLD_DAY);
    }

    @Test
    void 화면이_본_값은_자릿수가_달라도_같은_값이면_받는다() {
        assertThatCode(() -> service().apply(ADMIN, split.id(),
                command(strategy.id(), values("117.00", "100.010", "110"), values("234.0", "50.010", "55"), null, null))).doesNotThrowAnyException();
    }

    @Test
    void 적용_기록이_이미_바뀌었으면_예외로_되돌린다() {
        doAnswer(_ -> false).when(splitStore).markApplied(any());

        assertThatThrownBy(() -> service().apply(ADMIN, split.id(), asComputed(null)))
                .isInstanceOf(IllegalStateException.class).hasMessage("이미 반영한 전략입니다.");
        verifyNoInteractions(publisher);
    }

    @Test
    void 보유_0_종가_null이면_행_없이_APPLIED() {
        ledger("0", null, null);

        service().apply(ADMIN, split.id(), command(strategy.id(), values("0", null, null), values("0", null, null), null, null));

        verify(positionStore, never()).save(any());
        assertThat(application.status()).isEqualTo(SplitApplicationStatus.APPLIED);
        assertThat(application.cyclePositionId()).isNull();
        assertThat(application.before()).isEqualTo(values("0", null, null));
        assertThat(application.applied()).isEqualTo(values("0", null, null));
    }

    @Test
    void 보유_0_종가_있으면_행을_추가한다() {
        ledger("0", null, "110.00");

        service().apply(ADMIN, split.id(), command(strategy.id(), values("0", null, "110.00"), values("0", null, "55.00"), null, null));

        assertThat(positions).hasSize(2);
        assertThat(positions.getLast().closingPrice()).isEqualByComparingTo("55.00");
        assertThat(application.cyclePositionId()).isEqualTo(positions.getLast().id());
    }

    @Test
    void 종료된_사이클도_환산한다() {
        strategy(StrategyType.INFINITE, StrategyStatus.PAUSED);
        cycle = aStrategyCycle().id(cycle.id()).strategyId(strategy.id()).endDate(LAST_OLD_DAY).endAmount(new BigDecimal("500.00")).build();
        ledger("0", null, "110.00");

        service().apply(ADMIN, split.id(), command(strategy.id(), values("0", null, "110.00"), values("0", null, "55.00"), null, null));

        assertThat(positions.getLast().closingPrice()).isEqualByComparingTo("55.00");
    }

    // 끝난 사이클의 예수금 행은 새 사이클로 이어지지 않는다(재개는 종료 금액으로 연다)
    @Test
    void 종료된_사이클에는_끝수_대금을_받지_않는다() {
        strategy(StrategyType.INFINITE, StrategyStatus.PAUSED);
        cycle = aStrategyCycle().id(cycle.id()).strategyId(strategy.id()).endDate(LAST_OLD_DAY).endAmount(new BigDecimal("500.00")).build();
        ledger("0", null, "110.00");
        String message = "종료된 사이클에는 끝수 대금을 기록할 수 없습니다.";

        assertThatThrownBy(() -> service().apply(ADMIN, split.id(), command(strategy.id(), values("0", null, "110.00"), values("0", null, "55.00"), "10", null)))
                .hasMessage(message);
        application = applied(values("0", null, "110.00"), values("0", null, "55.00"), null);
        assertThatThrownBy(() -> service().recordCashInLieu(ADMIN, split.id(), strategy.id(), BigDecimal.TEN)).hasMessage(message);
        assertNothingWritten();
    }

    @Test
    void 반영_뒤_투자금을_고쳐도_before와_applied는_그대로다() {
        service().apply(ADMIN, split.id(), asComputed(null));
        ledger("300", "48.00", "55.00"); // 반영 뒤 주식 추가

        SplitApplicationView view = service().applications(split.id()).getFirst();
        assertThat(view.before()).isEqualTo(values("117", "100.01", "110.00"));
        assertThat(view.applied()).isEqualTo(values("234", "50.01", "55.00"));
        assertThat(view.computed()).isNull();
        assertThat(view.reasonRequiredMessage()).isNull();

        // 행을 만들지 않은 반영도 두 값이 남는다
        application = pending();
        ledger("0", null, null);
        service().apply(ADMIN, split.id(), command(strategy.id(), values("0", null, null), values("0", null, null), null, null));
        ledger("5", "50.00", "55.00");
        SplitApplicationView empty = service().applications(split.id()).getFirst();
        assertThat(empty.before()).isEqualTo(values("0", null, null));
        assertThat(empty.applied()).isEqualTo(values("0", null, null));
    }

    // ── 사유로 풀 수 없는 거절 ──

    @Test
    void 비율이_미정이면_계산값_없이_막는다() {
        givenSplit(EX_DATE, null, StockSplitStatus.DETECTED);

        assertThat(service().applications(split.id()).getFirst().computed()).isNull();
        assertBlocked(service(), "분할 비율이 정해지지 않았습니다.");
    }

    @Test
    void 발효_전이면_거절하고_대기_기록도_만들지_않는다() {
        StockSplitService early = serviceAt(JUST_EFFECTIVE.minusSeconds(1), splitGuard);

        assertBlocked(early, "분할이 아직 발효되지 않았습니다.");
        verify(splitGuard, never()).ensurePending(any());
    }

    @Test
    void 해제한_분할이면_거절한다() {
        givenSplit(EX_DATE, ONE_TO_TWO, StockSplitStatus.DISMISSED);

        assertBlocked(service(), "해제한 분할입니다.");
        verify(splitGuard, never()).ensurePending(any());
    }

    @Test
    void 이미_반영했으면_거절한다() {
        application = applied(values("117", "100.01", "110.00"), values("234", "50.01", "55.00"), null);

        assertThatThrownBy(() -> service().apply(ADMIN, split.id(), asComputed("확인함")))
                .isInstanceOf(IllegalStateException.class).hasMessage("이미 반영한 전략입니다.");
        assertNothingWritten();
    }

    @Test
    void 다른_종목_전략은_거절한다() {
        assertThatThrownBy(() -> service().apply(ADMIN, split.id(),
                command(UUID.randomUUID(), values("117", "100.01", "110.00"), values("234", "50.01", "55.00"), null, "확인함")))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("이 분할의 반영 대상 전략이 아닙니다.");
        assertNothingWritten();
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = {"PLANNED", "SUBMITTING", "PLACED"})
    void 분할일_이후_미종결_주문이_있으면_거절한다(OrderStatus status) {
        openOrder(FIRST_NEW_DAY, status);

        assertBlocked(service(), switch (status) {
            case PLANNED -> "전략을 일시정지하거나 주문을 취소";
            case SUBMITTING -> "접수 결과를 먼저 정정";
            default -> "체결 전 주문";
        });
    }

    // 발효 직후에는 분할 전날(KST 오늘) 계획이 남아 있을 수 있다
    @Test
    void 오늘_계획_주문이_남아_있으면_거절한다() {
        openOrder(LAST_OLD_DAY, OrderStatus.PLANNED);

        assertBlocked(serviceAt(JUST_EFFECTIVE, splitGuard), "전략을 일시정지하거나 주문을 취소");
    }

    // 환산해야 보류한 리포트가 진행된다 — 막으면 교착한다
    @Test
    void 분할일_세션이_마감한_접수_주문은_거절_사유가_아니다() {
        openOrder(FIRST_NEW_DAY, OrderStatus.PLACED);
        unreported(FIRST_NEW_DAY);

        SplitApplicationView view = serviceAt(AFTER_EX_CLOSE, splitGuard).applications(split.id()).getFirst();
        assertThat(view.blockedReason()).isNull();
        assertThat(view.reasonRequiredMessage()).isNull();
        serviceAt(AFTER_EX_CLOSE, splitGuard).apply(ADMIN, split.id(), asComputed(null));
        verify(batchRunStore, never()).markClosedBySplit(any(), any(), any());

        // 결과를 모르는 주문은 마감 뒤에도 막는다
        application = pending();
        openOrder(FIRST_NEW_DAY, OrderStatus.SUBMITTING);
        assertThat(serviceAt(AFTER_EX_CLOSE, splitGuard).applications(split.id()).getFirst().blockedReason()).contains("접수 결과를 먼저 정정");
    }

    @Test
    void 가까운_날짜에_같은_종목_분할이_또_있으면_반영을_거절한다() {
        others.add(new StockSplit(UUID.randomUUID(), TQQQ, EX_DATE.plusDays(1), null, StockSplitSource.PRICE_CHECK, null, StockSplitStatus.DETECTED));

        assertBlocked(service(), "같은 종목의 분할이 가까운 날짜에 하나 더 있습니다. 잘못된 쪽을 해제해야 반영할 수 있습니다.");
    }

    @Test
    void 멀거나_해제했거나_다른_종목인_분할은_반영을_막지_않는다() {
        others.add(new StockSplit(UUID.randomUUID(), TQQQ, EX_DATE.minusDays(1), null, StockSplitSource.PRICE_CHECK, null, StockSplitStatus.DISMISSED));
        others.add(new StockSplit(UUID.randomUUID(), SOXL, EX_DATE, null, StockSplitSource.PRICE_CHECK, null, StockSplitStatus.DETECTED));
        others.add(new StockSplit(UUID.randomUUID(), TQQQ, LocalDate.of(2026, 11, 2), ONE_TO_TWO, StockSplitSource.ADMIN, null, StockSplitStatus.DETECTED)); // 10번째 앞 세션

        assertThat(service().applications(split.id()).getFirst().blockedReason()).isNull();

        others.add(new StockSplit(UUID.randomUUID(), TQQQ, LocalDate.of(2026, 11, 3), ONE_TO_TWO, StockSplitSource.ADMIN, null, StockSplitStatus.DETECTED)); // 9번째
        assertThat(service().applications(split.id()).getFirst().blockedReason()).contains("하나 더 있습니다");
    }

    // 마감 리포트가 사이클을 끝내고 새 사이클을 여는 사이에 환산하면 새 사이클이 분할 전 종가로 열린다
    @Test
    void 운영_중_전략의_사이클이_끝나_있으면_거절한다() {
        cycle = aStrategyCycle().id(cycle.id()).strategyId(strategy.id()).endDate(LAST_OLD_DAY).endAmount(new BigDecimal("500.00")).build();

        assertBlocked(service(), "새 사이클을 여는 중");
    }

    @Test
    void 원장이_없으면_목록은_나오고_반영은_막는다() {
        positions.clear();

        assertBlocked(service(), "원장 기록이 없습니다.");
    }

    @ParameterizedTest
    @CsvSource(value = {
            "-1,50.01,55.00,null,보유 수량은 0 이상의 정수",
            "233.5,50.01,55.00,null,보유 수량은 0 이상의 정수",
            "234,null,55.00,null,평단",
            "234,0,55.00,null,평단",
            "0,50.01,55.00,null,평단",
            "234,50.011,55.00,null,소수 2자리",
            "234,50.01,0,null,종가",
            "234,50.01,55.001,null,소수 2자리",
            "234,50.01,55.00,0,끝수 대금",
            "234,50.01,55.00,-1,끝수 대금",
            "234,50.01,55.00,1.001,소수 2자리"}, nullValues = "null")
    void 잘못된_입력값은_거절한다(String holdings, String avgPrice, String closingPrice, String cash, String message) {
        assertThatThrownBy(() -> service().apply(ADMIN, split.id(),
                command(strategy.id(), values("117", "100.01", "110.00"), values(holdings, avgPrice, closingPrice), cash, "확인함")))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining(message);
        assertNothingWritten();
    }

    // ── 사유가 있으면 통과하는 조건 ──

    @Test
    void 분할_전_거래일이_미리포트면_거절하고_사유가_있으면_통과한다() {
        unreported(LAST_OLD_DAY, FIRST_NEW_DAY);

        SplitApplicationView view = assertNeedsReason(service(), asComputed(null), "그날 체결을 입력값에 포함해야 합니다");

        assertThat(view.closedTradeDates()).containsExactly(LAST_OLD_DAY); // 분할일 이후 거래일은 닫지 않는다
        verify(batchRunStore).markClosedBySplit(LAST_OLD_DAY, strategy.id(), BEFORE_OPEN);
        verify(batchRunStore, times(1)).markClosedBySplit(any(), any(), any());
    }

    // 주문이 없는 VR도 분할 전날 리포트가 원장 행을 쓴다
    @Test
    void 분할_전날_리포트가_남아_있으면_주문이_없는_VR도_사유가_필요하다() {
        strategy(StrategyType.VR, StrategyStatus.ACTIVE);
        when(batchRunStore.findPhase(TradingBatchJob.CLOSE, LAST_OLD_DAY)).thenReturn(Optional.of(TradingBatchPhase.PLACED));

        SplitApplicationView view = assertNeedsReason(serviceAt(JUST_EFFECTIVE, splitGuard), asComputed(null), LAST_OLD_DAY.toString());

        assertThat(view.closedTradeDates()).containsExactly(LAST_OLD_DAY);
        verify(batchRunStore).markClosedBySplit(LAST_OLD_DAY, strategy.id(), JUST_EFFECTIVE);
    }

    @Test
    void 분할_전날_리포트가_끝났거나_기다릴_리포트가_없으면_사유_없이_통과한다() {
        strategy(StrategyType.VR, StrategyStatus.ACTIVE);
        when(batchRunStore.findPhase(TradingBatchJob.CLOSE, LAST_OLD_DAY)).thenReturn(Optional.of(TradingBatchPhase.PLACED));
        when(batchRunStore.isReported(LAST_OLD_DAY, strategy.id())).thenReturn(true);
        assertThat(serviceAt(JUST_EFFECTIVE, splitGuard).applications(split.id()).getFirst().reasonRequiredMessage()).isNull();

        when(batchRunStore.isReported(LAST_OLD_DAY, strategy.id())).thenReturn(false);
        when(batchRunStore.findPhase(TradingBatchJob.CLOSE, LAST_OLD_DAY)).thenReturn(Optional.empty());
        assertThat(serviceAt(JUST_EFFECTIVE, splitGuard).applications(split.id()).getFirst().reasonRequiredMessage()).isNull();
    }

    @Test
    void 분할_전_결과_불명_주문은_날짜와_관계없이_사유가_필요하고_그날을_닫는다() {
        LocalDate old = LocalDate.of(2026, 11, 5);
        openOrder(old, OrderStatus.SUBMITTING);

        SplitApplicationView view = assertNeedsReason(service(), asComputed(null), "그날 체결을 입력값에 포함해야 합니다");

        assertThat(view.closedTradeDates()).containsExactly(old);
        verify(batchRunStore).markClosedBySplit(old, strategy.id(), BEFORE_OPEN);
    }

    @Test
    void 개장_뒤에_생긴_원장_행이_있으면_계산값을_주지_않고_사유를_요구한다() {
        ledger("117", "100.01", "110.00", Instant.parse("2026-11-16T14:30:00Z")); // 분할일 개장 시각
        SplitApplicationView listed = service().applications(split.id()).getFirst();
        assertThat(listed.computed()).isNull();

        assertNeedsReason(service(), asComputed(null), "분할일 개장 뒤에 생긴 원장 행");

        ledger("117", "100.01", "110.00", Instant.parse("2026-11-16T14:29:59Z"));
        application = pending();
        assertThat(service().applications(split.id()).getFirst().computed()).isNotNull();
    }

    // 추가·인출은 최신 행을 제자리에서 고쳐 행 시각이 그대로다 — 발효 뒤에 바뀐 수량은 분할 전 기준인지 알 수 없다
    @ParameterizedTest
    @CsvSource({"INJECT,10", "WITHDRAW,-10"})
    void 발효_뒤에_주식을_추가하거나_인출했으면_계산값을_주지_않고_사유를_요구한다(CycleCapitalEvent.Kind kind, String shares) {
        capitalEvent(kind, shares, JUST_EFFECTIVE);
        assertThat(service().applications(split.id()).getFirst().computed()).isNull();

        assertNeedsReason(service(), asComputed(null), "분할 발효 뒤에 주식을 추가하거나 인출");
    }

    @Test
    void 발효_전의_추가나_예수금만_바꾼_조정은_계산값을_그대로_준다() {
        capitalEvent(CycleCapitalEvent.Kind.INJECT, "10", JUST_EFFECTIVE.minusSeconds(1));
        assertThat(service().applications(split.id()).getFirst().computed()).isNotNull();

        capitalEvent(CycleCapitalEvent.Kind.RESET, "0.00", JUST_EFFECTIVE.plusSeconds(1));
        assertThat(service().applications(split.id()).getFirst().computed()).isNotNull();
        service().apply(ADMIN, split.id(), asComputed(null));
    }

    private void capitalEvent(CycleCapitalEvent.Kind kind, String shares, Instant occurredAt) {
        when(cycleStore.findCapitalEvents(List.of(cycle.id()))).thenReturn(List.of(new CycleCapitalEvent(UUID.randomUUID(), cycle.id(),
                positions.getLast().id(), kind, BigDecimal.ZERO, new BigDecimal(shares), BigDecimal.ZERO, occurredAt)));
    }

    @Test
    void 병합으로_보유가_0이_되면_사유가_필요하다() {
        ledger("1", "100.00", "110.00");
        givenSplit(EX_DATE, new SplitRatio(BigDecimal.TWO, BigDecimal.ONE), StockSplitStatus.DETECTED);

        assertNeedsReason(service(), command(strategy.id(), values("1", "100.00", "110.00"), values("0", null, "220.00"), null, null), "보유가 0이 됩니다");
        assertThat(positions.getLast().holdings()).isZero();
    }

    @Test
    void 사유로_통과할_수_있는_조건은_blockedReason이_아니라_reasonRequiredMessage에_담는다() {
        unreported(LAST_OLD_DAY);
        ledger("117", "100.01", "110.00", Instant.parse("2026-11-16T14:30:00Z"));

        SplitApplicationView view = service().applications(split.id()).getFirst();

        assertThat(view.blockedReason()).isNull();
        assertThat(view.reasonRequiredMessage()).contains(LAST_OLD_DAY.toString()).contains("분할일 개장 뒤에 생긴 원장 행");
        assertThat(view.closedTradeDates()).containsExactly(LAST_OLD_DAY);
    }

    // ── 끝수 대금 ──

    @Test
    void 끝수_대금은_행을_추가하고_한_번만_받는다() {
        application = applied(values("117", "100.01", "110.00"), values("58", "200.02", "220.00"), null);
        ledger("58", "200.02", "220.00");

        SplitApplicationView view = service().recordCashInLieu(ADMIN, split.id(), strategy.id(), new BigDecimal("12.34"));

        assertThat(positions).hasSize(2);
        assertThat(positions.getLast().deposit()).isEqualByComparingTo("512.34");
        assertThat(positions.getLast().holdings()).isEqualByComparingTo("58");
        assertThat(positions.getLast().avgPrice()).isEqualByComparingTo("200.02");
        assertThat(positions.getLast().closingPrice()).isEqualByComparingTo("220.00");
        verify(cycleStore, never()).saveCapitalEvent(any()); // 원금이 아니라 손익이다
        verify(publisher).publishEvent(new StrategyCapitalChangedEvent(account.userId()));
        assertThat(view.application().cashInLieu()).isEqualByComparingTo("12.34");
        assertThat(view.applied()).isEqualTo(values("58", "200.02", "220.00"));

        assertThatThrownBy(() -> service().recordCashInLieu(ADMIN, split.id(), strategy.id(), new BigDecimal("12.34")))
                .isInstanceOf(IllegalStateException.class).hasMessage("끝수 대금을 이미 기록했습니다.");
        assertThat(positions).hasSize(2);
    }

    @Test
    void 끝수_대금은_반영_뒤에_양수로_마감_리포트_밖에서만_받는다() {
        StockSplitService service = service();
        assertThatThrownBy(() -> service.recordCashInLieu(ADMIN, split.id(), strategy.id(), BigDecimal.TEN))
                .isInstanceOf(IllegalStateException.class).hasMessage("분할을 반영한 뒤에 끝수 대금을 기록할 수 있습니다.");
        application = applied(values("117", "100.01", "110.00"), values("58", "200.02", "220.00"), null);
        assertThatThrownBy(() -> service.recordCashInLieu(ADMIN, split.id(), strategy.id(), BigDecimal.ZERO))
                .isInstanceOf(IllegalArgumentException.class);
        when(batchRunStore.hasUnreportedBefore(any(), eq(strategy.id()))).thenReturn(true);
        assertThatThrownBy(() -> service.recordCashInLieu(ADMIN, split.id(), strategy.id(), BigDecimal.TEN))
                .isInstanceOf(IllegalStateException.class).hasMessage("마감 리포트가 끝나기 전에는 끝수 대금을 기록할 수 없습니다.");
        assertNothingWritten();
    }

    // ── 목록 ──

    @Test
    void 목록은_대기_기록을_만들고_증권사_보유수량을_함께_준다() {
        when(portfolioPort.getPresentBalance(account.toBrokerRef())).thenReturn(balance());

        SplitApplicationView view = service().applications(split.id()).getFirst();

        verify(splitGuard).ensurePending(split);
        assertThat(view.brokerQuantity()).isEqualByComparingTo("234");
        assertThat(view.before()).isEqualTo(values("117", "100.01", "110.00"));
        assertThat(view.computed().holdings()).isEqualByComparingTo("234");
        assertThat(view.applied()).isNull();
        assertThat(view.blockedReason()).isNull();
        assertThat(view.reasonRequiredMessage()).isNull();
    }

    private static PresentBalanceResult balance() {
        return new PresentBalanceResult(List.of(new PresentBalanceResult.Item(TQQQ, 234, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE,
                BigDecimal.ONE, BigDecimal.ONE, "NASD")), null, null, null, null, null);
    }

    @Test
    void 분할_목록은_발효_시각과_대기_반영_수를_함께_준다() {
        when(splitStore.findAll()).thenAnswer(_ -> List.of(split));
        when(splitGuard.countUnapplied(any())).thenReturn(3);
        application = applied(values("117", "100.01", "110.00"), values("234", "50.01", "55.00"), null);

        assertThat(service().list()).containsExactly(new StockSplitSummary(split, JUST_EFFECTIVE, 3, 1));
    }

    @Test
    void 해제한_분할의_대기_수는_0이다() {
        givenSplit(EX_DATE, ONE_TO_TWO, StockSplitStatus.DISMISSED);
        when(splitStore.findAll()).thenAnswer(_ -> List.of(split));
        when(splitGuard.countUnapplied(any())).thenReturn(3);

        assertThat(service().list()).containsExactly(new StockSplitSummary(split, JUST_EFFECTIVE, 0, 0));
    }

    // 공시 점검은 캘린더를 아직 적재하지 않은 해의 분할도 저장한다
    @Test
    void 캘린더가_없는_분할이_있어도_분할_목록은_나온다() {
        when(splitStore.findAll()).thenAnswer(_ -> List.of(split));
        doThrow(new IllegalStateException("시장 세션 미적재")).when(calendar).findSession(any());

        assertThat(service().list()).singleElement().satisfies(summary -> assertThat(summary.effectiveAt()).isNull());
    }

    // 응답의 computed는 비우지만 감사 기록에는 비교한 계산값이 필요하다
    @Test
    void 반영_결과는_비교한_계산값과_분할을_감사_기록용으로_준다() {
        SplitApplicationView view = service().apply(ADMIN, split.id(),
                command(strategy.id(), values("117", "100.01", "110.00"), values("230", "50.01", "55.00"), null, "증권사 수량에 맞춤"));

        assertThat(view.split()).isEqualTo(split);
        assertThat(view.computed()).isNull();
        assertThat(view.computedAtApply().holdings()).isEqualByComparingTo("234");
        assertThat(view.applied().holdings()).isEqualByComparingTo("230");
    }

    @Test
    void 증권사_조회가_실패해도_목록은_나온다() {
        doThrow(new IllegalStateException("조회 실패")).when(portfolioPort).getPresentBalance(any());
        assertThat(service().applications(split.id())).singleElement().satisfies(view -> assertThat(view.brokerQuantity()).isNull());

        // 모의계좌는 조회하지 않는다
        org.mockito.Mockito.clearInvocations(portfolioPort);
        when(accountPort.findById(account.id())).thenReturn(Optional.of(anAccount().id(account.id()).broker(Broker.MOCK).build()));
        assertThat(service().applications(split.id())).singleElement().satisfies(view -> assertThat(view.brokerQuantity()).isNull());
        verifyNoInteractions(portfolioPort);
    }

    // ── 등록·확정·해제 ──

    @Test
    void 등록하면_관리자_분할로_저장하고_보정을_다시_맞춘다() {
        when(splitStore.insertIfAbsent(any())).thenReturn(true);

        StockSplit created = service().register(ADMIN, new RegisterSplitCommand(SOXL, EX_DATE, ONE_TO_TWO));

        assertThat(created.id()).isNotNull();
        assertThat(created).isEqualTo(new StockSplit(created.id(), SOXL, EX_DATE, ONE_TO_TWO, StockSplitSource.ADMIN, null, StockSplitStatus.DETECTED));
        verify(splitStore).insertIfAbsent(created);
        verify(splitStore).save(created, ADMIN);
        verify(splitGuard).refreshPrices(Set.of(SOXL));
    }

    @Test
    void 같은_날짜의_분할이_있으면_등록하지_않는다() {
        when(splitStore.insertIfAbsent(any())).thenReturn(false);

        assertThatThrownBy(() -> service().register(ADMIN, new RegisterSplitCommand(TQQQ, EX_DATE, ONE_TO_TWO)))
                .isInstanceOf(IllegalStateException.class).hasMessage("같은 종목과 날짜의 분할이 이미 있습니다. 그 분할을 확정해야 합니다.");
        verify(splitStore, never()).save(any(), any());
        verifyNoInteractions(splitGuard);
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-11-14", "2026-11-15"})
    void 캘린더에_없는_분할일은_등록과_확정을_거절한다(LocalDate closed) {
        assertThatThrownBy(() -> service().register(ADMIN, new RegisterSplitCommand(TQQQ, closed, ONE_TO_TWO)))
                .isInstanceOf(IllegalStateException.class).hasMessage("분할일이 휴장일이라 거래 세션이 없습니다.");
        assertThatThrownBy(() -> service().confirm(ADMIN, split.id(), new ConfirmSplitCommand(closed, ONE_TO_TWO)))
                .isInstanceOf(IllegalStateException.class).hasMessage("분할일이 휴장일이라 거래 세션이 없습니다.");

        // 그 해 캘린더가 없으면 조회가 예외다 — 그 분할은 종목의 배치 검사와 리포트를 전부 막는다
        doThrow(new IllegalStateException("캘린더가 없습니다.")).when(calendar).findSession(any());
        assertThatThrownBy(() -> service().register(ADMIN, new RegisterSplitCommand(TQQQ, LocalDate.of(2030, 1, 7), ONE_TO_TWO))).isInstanceOf(IllegalStateException.class);
        verify(splitStore, never()).insertIfAbsent(any());
        verify(splitStore, never()).save(any(), any());
        verifyNoInteractions(splitGuard);
    }

    // 2062-11-16은 적재하지 않은 해, 나머지는 날짜 계산이나 DB 조회가 넘치는 값
    @ParameterizedTest
    @ValueSource(strings = {"2062-11-16", "+999999999-12-31", "-999999999-01-01"})
    void 시장_캘린더_밖의_날짜는_내부_문구_없이_거절한다(LocalDate exDate) {
        doThrow(new IllegalStateException("시장 세션 미적재: " + exDate)).when(calendar).findSession(any());
        String message = "시장 캘린더에 없는 날짜라 분할일로 쓸 수 없습니다.";
        assertThatThrownBy(() -> service().register(ADMIN, new RegisterSplitCommand(TQQQ, exDate, ONE_TO_TWO)))
                .isInstanceOf(IllegalStateException.class).hasMessage(message);
        assertThatThrownBy(() -> service().confirm(ADMIN, split.id(), new ConfirmSplitCommand(exDate, ONE_TO_TWO)))
                .isInstanceOf(IllegalStateException.class).hasMessage(message);
        verify(splitStore, never()).insertIfAbsent(any());
        verify(splitStore, never()).save(any(), any());
    }

    // 분할일 세션은 있어도 직전 세션이 앞 해라 적재되지 않은 경우
    @Test
    void 직전_세션의_캘린더가_없어도_내부_문구_없이_거절한다() {
        doThrow(new IllegalStateException("시장 세션 미적재: 2026-11-15")).when(calendar).findSession(LocalDate.of(2026, 11, 16));
        assertThatThrownBy(() -> service().register(ADMIN, new RegisterSplitCommand(TQQQ, EX_DATE, ONE_TO_TWO)))
                .isInstanceOf(IllegalStateException.class).hasMessage("시장 캘린더에 없는 날짜라 분할일로 쓸 수 없습니다.");
    }

    @Test
    void 비율이나_날짜가_없으면_등록과_확정을_거절한다() {
        assertThatThrownBy(() -> service().register(ADMIN, new RegisterSplitCommand(TQQQ, EX_DATE, null))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service().register(ADMIN, new RegisterSplitCommand(null, EX_DATE, ONE_TO_TWO))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service().confirm(ADMIN, split.id(), new ConfirmSplitCommand(null, ONE_TO_TWO))).isInstanceOf(IllegalArgumentException.class);
        verify(splitStore, never()).save(any(), any());
    }

    @Test
    void 해제한_분할을_확정하면_DETECTED로_되돌아가고_다음_배치부터_대기가_생긴다() {
        givenSplit(EX_DATE.minusDays(3), null, StockSplitStatus.DISMISSED);

        StockSplit confirmed = service().confirm(ADMIN, split.id(), new ConfirmSplitCommand(EX_DATE, ONE_TO_TWO));

        assertThat(confirmed.status()).isEqualTo(StockSplitStatus.DETECTED);
        assertThat(confirmed.exDate()).isEqualTo(EX_DATE);
        assertThat(confirmed.ratio()).isEqualTo(ONE_TO_TWO);
        assertThat(confirmed.source()).isEqualTo(StockSplitSource.ADMIN); // 공시 점검이 덮어쓰지 않는다
        assertThat(confirmed.externalId()).isEqualTo("ca-1");
        verify(splitStore).save(confirmed, ADMIN);
        verify(splitStore).deletePending(split.id()); // 옛 날짜 기준 대상은 지운다
        verify(splitGuard, never()).ensurePending(any()); // 새 대상은 다른 트랜잭션이 만든다
        verify(splitGuard).refreshPrices(Set.of(TQQQ));

        service().applications(split.id());
        verify(splitGuard).ensurePending(confirmed);
    }

    @Test
    void 날짜가_그대로면_대기_기록을_지우지_않고_다른_분할의_날짜로는_바꾸지_못한다() {
        service().confirm(ADMIN, split.id(), new ConfirmSplitCommand(EX_DATE, new SplitRatio(BigDecimal.ONE, BigDecimal.TEN)));
        verify(splitStore, never()).deletePending(any());

        others.add(new StockSplit(UUID.randomUUID(), TQQQ, EX_DATE.plusDays(1), null, StockSplitSource.PRICE_CHECK, null, StockSplitStatus.DISMISSED));
        assertThatThrownBy(() -> service().confirm(ADMIN, split.id(), new ConfirmSplitCommand(EX_DATE.plusDays(1), ONE_TO_TWO)))
                .isInstanceOf(IllegalStateException.class).hasMessage("같은 종목과 날짜의 분할이 이미 있습니다. 그 분할을 확정해야 합니다.");
        verify(splitStore, times(1)).save(any(), any());
    }

    @Test
    void 확정이_실패하는_동안_해제와_반영이_겹치지_않는다() {
        service().confirm(ADMIN, split.id(), new ConfirmSplitCommand(EX_DATE, ONE_TO_TWO));
        service().dismiss(ADMIN, split.id());

        // 둘 다 분할 행을 잠근 다음에 반영 여부를 읽고 쓴다(반영은 위의 순서 테스트가 본다)
        InOrder order = inOrder(splitStore);
        for (int i = 0; i < 2; i++) {
            order.verify(splitStore).lockForUpdate(split.id());
            order.verify(splitStore).findApplications(split.id());
            order.verify(splitStore).save(any(), eq(ADMIN));
        }
    }

    @Test
    void 환산한_전략이_있으면_확정과_해제를_거절한다() {
        application = applied(values("117", "100.01", "110.00"), values("234", "50.01", "55.00"), null);
        String message = "이미 반영한 전략이 있어 분할을 바꾸거나 해제할 수 없습니다.";

        assertThatThrownBy(() -> service().confirm(ADMIN, split.id(), new ConfirmSplitCommand(EX_DATE, ONE_TO_TWO)))
                .isInstanceOf(IllegalStateException.class).hasMessage(message);
        assertThatThrownBy(() -> service().dismiss(ADMIN, split.id())).isInstanceOf(IllegalStateException.class).hasMessage(message);
        verify(splitStore, never()).save(any(), any());
        verifyNoInteractions(splitGuard);
    }

    @Test
    void 해제하면_다음_조회부터_보정이_풀린다() {
        // 11-02~11-13 평일 종가가 모두 100 — 시세가 분할로 조정되지 않았다
        String bars = LocalDate.of(2026, 11, 2).datesUntil(EX_DATE).filter(d -> d.getDayOfWeek().getValue() <= 5)
                .map(d -> "{\"t\":\"" + d + "T05:00:00Z\",\"o\":100,\"h\":100,\"l\":100,\"c\":100,\"v\":1}").collect(Collectors.joining(","));
        Clock clock = Clock.fixed(BEFORE_OPEN, TimeZones.KST);
        MarketDataClient marketData = MarketDataClientFixture.answeringBars("{\"bars\":{\"TQQQ\":[" + bars + "]},\"next_page_token\":null}", clock);
        StockSplitService service = serviceAt(BEFORE_OPEN, new SplitGuard(splitStore, mock(CyclePositionStore.class), mock(TradingBatchRunStore.class), marketData, calendar, times, mock(PrivacyTradePort.class),
                new TradingBatchGuard(publisher), publisher, clock));

        service.confirm(ADMIN, split.id(), new ConfirmSplitCommand(EX_DATE, ONE_TO_TWO));
        assertThat(marketData.closesBefore(List.of(TQQQ), EX_DATE).get(TQQQ)).isEqualByComparingTo("50");

        service.dismiss(ADMIN, split.id());
        assertThat(split.status()).isEqualTo(StockSplitStatus.DISMISSED);
        assertThat(marketData.closesBefore(List.of(TQQQ), EX_DATE).get(TQQQ)).isEqualByComparingTo("100");

        // 비율을 바로잡아 다시 확정하면 새 값으로 건다
        service.confirm(ADMIN, split.id(), new ConfirmSplitCommand(EX_DATE, new SplitRatio(BigDecimal.ONE, BigDecimal.TEN)));
        assertThat(marketData.closesBefore(List.of(TQQQ), EX_DATE).get(TQQQ)).isEqualByComparingTo("10");

        // 새로 등록해도 건다
        service.dismiss(ADMIN, split.id());
        doAnswer(call -> {
            split = call.getArgument(0);
            return true;
        }).when(splitStore).insertIfAbsent(any());
        service.register(ADMIN, new RegisterSplitCommand(TQQQ, EX_DATE, ONE_TO_TWO));
        assertThat(marketData.closesBefore(List.of(TQQQ), EX_DATE).get(TQQQ)).isEqualByComparingTo("50");
    }

    // ── 보유수량 관찰 로그 ──

    private List<String> observed() {
        Logger logger = (Logger) LoggerFactory.getLogger(StockSplitService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            service().logBrokerHoldings(split);
        } finally {
            logger.detachAppender(appender);
        }
        return appender.list.stream().map(ILoggingEvent::getFormattedMessage).filter(m -> m.contains("보유수량")).toList();
    }

    @Test
    void 증권사와_원장의_보유수량을_이어서_읽어_남긴다() {
        when(portfolioPort.getPresentBalance(account.toBrokerRef())).thenReturn(balance());
        when(positionStore.findLatestOneByStrategyId(strategy.id())).thenAnswer(_ -> Optional.of(positions.getLast()));

        List<String> logs = observed();

        assertThat(logs).singleElement().asString()
                .matches("\\[strategyId=" + strategy.id() + "] 분할 보유수량 확인 — 증권사 \\d+, 원장 117, 분할일 2026-11-16")
                .doesNotContain(account.accountNo());
        var order = inOrder(portfolioPort, positionStore);
        order.verify(portfolioPort).getPresentBalance(any());
        order.verify(positionStore).findLatestOneByStrategyId(strategy.id());
    }

    @Test
    void 모의계좌와_보관한_전략의_보유수량은_묻지_않는다() {
        when(accountPort.findById(account.id())).thenReturn(Optional.of(anAccount().id(account.id()).broker(Broker.MOCK).build()));
        assertThat(observed()).isEmpty();

        when(accountPort.findById(account.id())).thenReturn(Optional.of(account));
        strategy(StrategyType.PRIVACY, StrategyStatus.ARCHIVED);
        assertThat(observed()).isEmpty();

        verifyNoInteractions(portfolioPort);
    }

    @Test
    void 한_계좌의_실패가_다음_계좌의_보유수량_확인을_막지_않는다() {
        Strategy broken = aStrategy().accountId(UUID.randomUUID()).ticker(TQQQ).build();
        Map<UUID, Strategy> both = new java.util.LinkedHashMap<>();
        both.put(broken.id(), broken);
        both.put(strategy.id(), strategy);
        when(strategyStore.findAllByIds(anyCollection())).thenReturn(both);
        when(accountPort.findById(broken.accountId())).thenThrow(new IllegalStateException("계좌 조회 실패"));
        when(portfolioPort.getPresentBalance(account.toBrokerRef())).thenReturn(balance());

        assertThat(observed()).hasSize(2).last().asString().contains(strategy.id().toString(), "증권사");
    }
}
