package com.kista.tradingcore.trading.application.service;
import com.kista.tradingcore.trading.application.event.SeedShortageEvent;
import com.kista.tradingcore.trading.application.event.TradingProblemEvent;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.domain.model.UnreportedDay;
import org.springframework.transaction.support.TransactionOperations;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import static com.kista.shared.support.FixedClockTestConfig.FIXED;
import com.kista.tradingcore.trading.application.service.support.TradingBatchGuard;
import com.kista.tradingcore.trading.application.service.support.TradingParallelRunner;
import com.kista.tradingcore.trading.application.service.support.TradingOrderPlanner;
import com.kista.tradingcore.trading.application.service.support.TradingBalanceLoader;
import com.kista.tradingcore.trading.application.service.support.TradingBatchRunState;
import com.kista.tradingcore.trading.adapter.out.persistence.TradingBatchRunStore;

import com.kista.shared.kernel.Broker;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.tradingcore.trading.application.event.TradingReportReadyEvent;
import com.kista.tradingcore.trading.application.event.CycleCompletedEvent;
import com.kista.tradingcore.trading.application.event.InsufficientBalanceEvent;
import com.kista.tradingcore.trading.application.event.MarketHolidayEvent;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import com.kista.tradingcore.broker.domain.model.MarketDataApiException;
import com.kista.tradingcore.broker.domain.model.BrokerAccountRef;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import com.kista.tradingcore.broker.domain.model.SellableQuantity;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.broker.domain.model.Execution;
import com.kista.tradingcore.broker.domain.model.OrderInstruction;
import com.kista.tradingcore.broker.domain.model.OrderResult;
import com.kista.tradingcore.broker.domain.model.PriceSnapshot;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.OrderTiming;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBase;
import com.kista.tradingcore.trading.domain.model.Strategy; import com.kista.tradingcore.trading.domain.model.*;
import com.kista.tradingcore.matching.domain.model.*;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.privacy.application.port.output.PrivacyTradePort; import com.kista.tradingcore.trading.application.port.output.*;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.broker.application.port.output.BrokerOrderCorrectionPort;
import com.kista.tradingcore.broker.application.port.output.BrokerPricePort;
import com.kista.tradingcore.broker.application.port.output.ExecutionPort;
import com.kista.tradingcore.broker.application.port.output.SellableQuantityPort;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.domain.creation.*;
import com.kista.tradingcore.matching.domain.strategy.*;
import com.kista.tradingcore.support.TradingFixtures;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import com.kista.tradingcore.broker.domain.model.BrokerCandle;
import com.kista.tradingcore.broker.domain.model.CancelOutcome;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.support.StubBrokerApiException;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.tradingcore.trading.domain.model.CycleRestartPolicy;
import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static com.kista.tradingcore.support.TradingFixtures.anOrder;

@ExtendWith(MockitoExtension.class)
class TradingServiceTest {

    @Mock MarketCalendarPort marketCalendarPort;
    @Mock BrokerPricePort tossPricePort;  // 시세 포트 mock
    @Mock BrokerOrderCorrectionPort brokerOrderPort;
    @Mock ExecutionPort tossExecutionPort; // 주문 실행 포트 mock
    @Mock InfiniteStrategy infiniteStrategy;
    @Mock ReverseInfiniteStrategy reverseStrategy;
    @Mock PrivacyStrategy privacyStrategy;
    @Mock OrderStore orderStore;
    @Mock CyclePositionStore cyclePositionStore;
    @Mock StrategyStore strategyStore; // 전략·버전 상세 — 주문 계산, 포지션 저장, 자동 일시중지, 계획 저장 직전 ACTIVE 재확인이 공유
    @Mock StrategyCycleStore strategyCycleStore;
    @Mock CycleSnapshotCreator cycleSnapshotCreator; // CycleRotationService: StrategyCycle+CyclePosition 원자 저장
    @Mock PrivacyTradePort privacyTradePort;
    @Mock com.kista.tradingcore.privacy.application.service.PrivacyTradeValidationService privacyValidation; // 장전 점검 — 기본 이슈 없음
    @Mock DcaPlanInputCollector dcaInputCollector; // DCA 입력 수집 — 기존 시나리오는 DCA 전략이 없어 미사용
    @Mock DcaExecutionRecorder dcaExecutionRecorder;
    @Mock SellableQuantityPort sellableQuantityPort;
    @Mock TradingUserProfilePort tradingUserProfilePort;
    @Mock VrStrategy vrStrategy; // VR 전략 주문 생성 mock (VrCycleOrderStrategy 조립용)
    @Mock VrCycleRolloverService vrRolloverService; // VR 롤오버 mock — 마감 리포트 도달 여부 검증용
    @Mock ApplicationEventPublisher eventPublisher; // 사이클 완료/시작·리포트 이벤트 발행 (헬퍼 컴포넌트 조립용)
    @Mock TradingBatchRunStore batchRunStore; // 재개 체크포인트 — 단계 기록·리포트 마커
    TradingBatchRunState runState; // 협조적 종료 상태 — 실인스턴스
    TradingService service;
    Function<TradingParallelRunner, TradingService> serviceWith; // 병렬 상한만 바꿔 같은 협력 객체로 서비스를 다시 만든다
    TradingReporter reporter; // 리포트 입력(기준표) 검증용 spy
    TradingCandidatePlanner candidatePlanner; // 계획 대상 검증용 spy
    @Mock SplitGuard splitGuard; // 주식분할 차단 — 기본은 아무것도 막지 않는다
    @Mock com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient marketData; // 공용 시세 — 전일종가·확정종가
    AccountBudgetLock budgetLock = spy(new AccountBudgetLock()); // 배치 allocator 경로용 실제 락 + 구간 추적

    static final LocalDate OPEN_TRADE_DATE = LocalDate.of(2026, 1, 7); // 개장 배치 거래일 — FIXED(1/6 12:00 KST) 다음 거래일

    static final BigDecimal PRICE = new BigDecimal("22.00");
    static final LocalDate TODAY = LocalDate.now(FIXED); // 마감 배치 거래일

    static final TradingAccount ACCOUNT = TradingFixtures.tradingAccount(UUID.randomUUID(), UUID.randomUUID());
    static final BrokerAccountRef ACCOUNT_REF = ACCOUNT.brokerRef();

    // Strategy + StrategyCycle — 기존 TradingCycle을 두 레이어로 분리
    static final Strategy STRATEGY = aStrategy().accountId(ACCOUNT.id()).build();
    static final UUID STRATEGY_VERSION_ID = UUID.randomUUID();
    static final StrategyCycle STRATEGY_CYCLE = aStrategyCycle()
            .strategyId(STRATEGY.id())
            .strategyVersionId(STRATEGY_VERSION_ID)
            .startAmount(new BigDecimal("1000.00"))
            .startDate(LocalDate.now(FIXED).minusDays(1))
            .build();

    // CyclePosition 기반 잔고 (TradingService가 Toss API 대신 이력에서 읽음)
    static final CyclePosition NORMAL_HISTORY = aCyclePosition()
            .id(null)
            .strategyCycleId(STRATEGY_CYCLE.id())
            .deposit(new BigDecimal("1000.00"))
            .closingPrice(new BigDecimal("22.00"))
            .avgPrice(new BigDecimal("20.00"))
            .holdings(BigDecimal.valueOf(10))
            .build();
    static final CyclePosition FRESH_HISTORY = aCyclePosition()
            .id(null)
            .strategyCycleId(STRATEGY_CYCLE.id())
            .deposit(new BigDecimal("1000.00"))
            .holdings(BigDecimal.valueOf(0))
            .build();
    static final CyclePosition LOW_HISTORY = aCyclePosition()
            .id(null)
            .strategyCycleId(STRATEGY_CYCLE.id())
            .deposit(new BigDecimal("10.00"))
            .closingPrice(new BigDecimal("22.00"))
            .avgPrice(new BigDecimal("20.00"))
            .holdings(BigDecimal.valueOf(5))
            .build();

    static final TradingUserProfile USER = TradingFixtures.tradingUserProfile(ACCOUNT.userId());

    private OrderResult brokerResult(String externalOrderId) {
        return new OrderResult(externalOrderId);
    }

    // 프로덕션 매핑과 동일한 규칙으로 기대 OrderInstruction 구성 — place() stub 매칭용
    private static OrderInstruction instructionOf(Order order) {
        return new OrderInstruction(order.ticker(), order.direction(), order.orderType(), order.quantity().intValueExact(), order.price(),
                order.id() == null ? null : order.id().toString()); // 프로덕션과 같이 주문 id를 멱등키로
    }

    // 공용 시세 확정 일봉 응답 — 종가만 의미 있다
    private static Map<StrategyTicker, BrokerCandle> bars(Map<StrategyTicker, BigDecimal> closes) {
        Map<StrategyTicker, BrokerCandle> bars = new HashMap<>();
        closes.forEach((t, c) -> bars.put(t, new BrokerCandle(LocalDate.now(FIXED).minusDays(1), c, c, c, c, 0)));
        return bars;
    }

    // 배치 시작 스냅샷 스텁 — fetcher가 계좌 현재가(getPrices)와 공용 시세 전일종가(closesBefore)를 따로 조회해 조립한다
    private void stubStartSnapshots(BrokerAccountRef ref, Map<StrategyTicker, PriceSnapshot> snaps) {
        Map<StrategyTicker, BigDecimal> currents = new HashMap<>();
        Map<StrategyTicker, BigDecimal> prevCloses = new HashMap<>();
        snaps.forEach((t, snap) -> {
            currents.put(t, snap.current());
            prevCloses.put(t, snap.prevClose());
        });
        lenient().when(tossPricePort.currentPrices(eq(ref), anyCollection())).thenReturn(currents);
        lenient().when(marketData.closesBefore(anyCollection(), any(LocalDate.class))).thenReturn(prevCloses);
    }

    @BeforeEach
    void setUp() throws Exception {
        // USER(TradingUserProfile) — notificationPrefs 비어있어 isNotificationEnabled()도 기본 true(활성)

        // 헬퍼 컴포넌트는 실제 인스턴스로 생성 — 기존 mock(cyclePositionStore, infiniteStrategy 등)이 그대로 동작
        runState = new TradingBatchRunState();
        TradingBalanceLoader balanceLoader = new TradingBalanceLoader(cyclePositionStore);
        TradingOrderPlanner orderPlanner = new TradingOrderPlanner(orderStore);
        CycleOrderStrategies cycleStrategies = new CycleOrderStrategies(List.of(
                new InfiniteCycleOrderStrategy(infiniteStrategy, reverseStrategy),
                new PrivacyCycleOrderStrategy(privacyStrategy),
                new VrCycleOrderStrategy(vrStrategy),
                new DcaCycleOrderStrategy())); // VR executeBatch 테스트용 · DCA 개장 주문 테스트용
        CycleOrderComputer orderComputer = TestCycleOrderComputers.create(
                cycleStrategies, cyclePositionStore, strategyStore,
                strategyCycleStore, orderStore, mock(com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient.class), mock(com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort.class));
        CycleRotationService rotationService = new CycleRotationService(
                strategyStore,
                cyclePositionStore, cycleSnapshotCreator, eventPublisher, cycleStrategies);


        BuyOrderPriceCapper priceCapper = new BuyOrderPriceCapper(orderStore, orderPlanner, cycleStrategies, strategyCycleStore);
        TradingPriceFetcher priceFetcher = new TradingPriceFetcher(tossPricePort, marketData, marketCalendarPort,
                new TradingParallelRunner(0), eventPublisher, privacyTradePort);
        // 계좌 현재가는 default 구현(getPrices 위임)을 그대로 타게 해 기존 getPrices 스텁을 재사용한다
        // KST 거래일 → 미국 세션일(전날) — 공용 시세 날짜 인자
        lenient().when(marketCalendarPort.usSessionDateOf(any())).thenAnswer(inv -> inv.<LocalDate>getArgument(0).minusDays(1));
        StrategyLedgerBudget ledgerBudget = new StrategyLedgerBudget(cyclePositionStore, orderStore, mock(TradingBatchRunStore.class), cycleStrategies);
        TradingOrderExecutor orderExecutor = new TradingOrderExecutor(orderStore, priceCapper, cycleStrategies, ledgerBudget,
                new AccountBudgetLock(), new OrderSubmitter(orderStore, brokerOrderPort, eventPublisher, new SimpleMeterRegistry()),
                new OrderSubmissionReconciler(orderStore, brokerOrderPort, strategyStore, eventPublisher, FIXED),
                eventPublisher, mock(DcaExecutionRecorder.class), marketCalendarPort, FIXED);
        // 계획 저장은 잠근 사이클이 그대로 열린 최신 사이클인지 다시 읽는다 — 기본은 방금 잠근 사이클
        ThreadLocal<UUID> lockedCycle = new ThreadLocal<>();
        Map<UUID, StrategyCycle> plannedCycles = new ConcurrentHashMap<>(); // 배치가 계획한 사이클 — 저장소의 같은 행
        lenient().doAnswer(inv -> {
            lockedCycle.set(inv.getArgument(0));
            return null;
        }).when(strategyCycleStore).lockForUpdate(any());
        lenient().when(strategyCycleStore.requireLatestByStrategyId(any()))
                .thenAnswer(inv -> plannedCycles.get(lockedCycle.get()));
        // 리포트 마커는 실제 저장소처럼 기억한다 — DONE 판정이 마커를 읽는다. 마감 단계 기본값은 접수 완료
        Set<String> reported = ConcurrentHashMap.newKeySet();
        lenient().doAnswer(inv -> reported.add(inv.getArgument(0) + "/" + inv.getArgument(1))).when(batchRunStore).markReported(any(), any());
        lenient().when(batchRunStore.isReported(any(), any())).thenAnswer(inv -> reported.contains(inv.getArgument(0) + "/" + inv.getArgument(1)));
        lenient().when(batchRunStore.findPhase(eq(TradingBatchJob.CLOSE), any())).thenReturn(Optional.of(TradingBatchPhase.PLACED));
        lenient().when(marketCalendarPort.findSession(any())).thenReturn(Optional.of(
                new com.kista.tradingcore.calendar.domain.model.MarketSessionTimes(
                        Instant.now(FIXED).minusSeconds(3600), Instant.now(FIXED).plusSeconds(1800))));
        // CyclePositionPersistor: 포지션 스냅샷 저장 책임 분리 (TradingReporter에서 추출)
        CyclePositionPersistor positionPersistor = new CyclePositionPersistor(
                cyclePositionStore, strategyStore,
                strategyCycleStore, rotationService, vrRolloverService, batchRunStore,
                TransactionOperations.withoutTransaction(), splitGuard);
        reporter = spy(new TradingReporter(
                tossExecutionPort, brokerOrderPort, orderStore,
                positionPersistor, batchRunStore, eventPublisher, FIXED));
        lenient().when(sellableQuantityPort.getSellableQuantity(any(), any()))
                .thenReturn(new SellableQuantity("SOXL", 100));
        lenient().when(orderStore.sumPlannedBuyByAccountAndDate(any(), any())).thenReturn(BigDecimal.ZERO);
        lenient().when(infiniteStrategy.buildCappedBuyOrders(any(), any(), anyList(), any()))
                .thenAnswer(invocation -> invocation.getArgument(2));
        lenient().when(cyclePositionStore.findLatestInfiniteDetails(any(), anyInt())).thenReturn(List.of());
        lenient().when(cyclePositionStore.saveInfiniteDetail(any())).thenAnswer(invocation -> invocation.getArgument(0));
        lenient().when(cyclePositionStore.save(any()))
                .thenAnswer(invocation -> {
                    CyclePosition position = invocation.getArgument(0);
                    return aCyclePosition()
                            .id(position.id() != null ? position.id() : UUID.randomUUID())
                            .strategyCycleId(position.strategyCycleId())
                            .deposit(position.deposit())
                            .closingPrice(position.closingPrice())
                            .avgPrice(position.avgPrice())
                            .holdings(position.holdings())
                            .createdAt(position.createdAt())
                            .build();
                });
        lenient().when(strategyStore.findActiveVersion(any()))
                .thenAnswer(invocation -> Optional.of(new StrategyVersion(STRATEGY_VERSION_ID, invocation.getArgument(0), 1, null)));
        lenient().when(strategyStore.findActiveInfiniteDetail(any()))
                .thenReturn(Optional.of(new StrategyInfiniteDetail(STRATEGY_VERSION_ID, 20)));
        lenient().when(strategyStore.findInfiniteDetail(any()))
                .thenAnswer(invocation -> Optional.of(new StrategyInfiniteDetail(invocation.getArgument(0), 20)));
        // MarketEventNotifier — TradingUserProfilePort/ApplicationEventPublisher를 직접 주입해 생성
        MarketEventNotifier marketEventNotifier = new MarketEventNotifier(tradingUserProfilePort, eventPublisher);
        TradingBatchGuard batchGuard = new TradingBatchGuard(eventPublisher);
        candidatePlanner = spy(new TradingCandidatePlanner(
                orderStore, orderComputer, orderPlanner, priceCapper, cycleStrategies,
                ledgerBudget, balanceLoader, eventPublisher, batchGuard, budgetLock, dcaInputCollector, dcaExecutionRecorder, new TradingParallelRunner(0), strategyCycleStore, strategyStore,
                TransactionOperations.withoutTransaction()));
        lenient().doAnswer(inv -> {
            inv.<List<TradingCandidatePlanner.CyclePlanCandidate>>getArgument(0).stream()
                    .map(candidate -> candidate.state().ctx().currentCycle()).forEach(cycle -> plannedCycles.put(cycle.id(), cycle));
            return inv.callRealMethod();
        }).when(candidatePlanner).saveAllocatedOrders(any(), any());
        lenient().when(strategyStore.lockIfActive(any())).thenReturn(true); // 저장 직전 재확인 — 기본은 여전히 ACTIVE
        serviceWith = parallelRunner -> new TradingService(
                marketCalendarPort, eventPublisher,
                orderStore,
                priceFetcher, orderExecutor, reporter,
                marketEventNotifier,
                parallelRunner,
                batchGuard, candidatePlanner, batchRunStore, runState, balanceLoader,
                splitGuard, new PrivacyBaseGuard(privacyValidation, eventPublisher), cyclePositionStore, FIXED);
        lenient().when(splitGuard.excludeBlocked(any(), any(), any())).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(splitGuard.excludeAbnormalPrices(any(), any(), any())).thenAnswer(inv -> inv.getArgument(0));
        lenient().when(splitGuard.screenPrivacyBase(any(), any(), any())).thenAnswer(inv -> inv.getArgument(0));
        service = serviceWith.apply(new TradingParallelRunner(0)); // 순차 모드 — 기존 테스트 결정성 보존
        // 기준표 장전 점검 기본값: 이슈 없음 — 가드 발동 시나리오만 개별 stub
        lenient().when(privacyValidation.inspect(any(PrivacyTradeBase.class)))
                .thenReturn(new com.kista.tradingcore.privacy.domain.model.PrivacyTradeValidationReport(List.of()));
    }

    static final BatchContext CONTEXT = new BatchContext(STRATEGY, STRATEGY_CYCLE, ACCOUNT, USER);

    // id·계좌·사이클이 없는 1주 주문 — 전략이 계산한 주문이나 증권사 응답 재료
    private static TradingFixtures.OrderBuilder template() {
        return anOrder().id(null).accountId(null).strategyCycleId(null).tradeDate(TODAY).quantity(BigDecimal.ONE);
    }

    // 사이클에 저장된 1주 주문
    private static TradingFixtures.OrderBuilder savedOrder(StrategyCycle cycle) {
        return anOrder().accountId(ACCOUNT.id()).strategyCycleId(cycle.id()).tradeDate(TODAY).quantity(BigDecimal.ONE);
    }

    // 전일 시작한 사이클
    private static StrategyCycle cycleOf(Strategy strategy, String startAmount) {
        return aStrategyCycle().strategyId(strategy.id()).strategyVersionId(UUID.randomUUID())
                .startAmount(new BigDecimal(startAmount)).startDate(TODAY.minusDays(1)).build();
    }

    // 10주 보유 원장
    private static CyclePosition positionOf(StrategyCycle cycle, String deposit, BigDecimal avgPrice) {
        return aCyclePosition().id(null).strategyCycleId(cycle.id()).deposit(new BigDecimal(deposit))
                .closingPrice(PRICE).avgPrice(avgPrice).holdings(BigDecimal.TEN).build();
    }

    // 상황 stub — 시장·원장·전략 계획은 엄격한 when(안 쓰이면 실패), 시세·체결은 lenient(경로에 따라 안 읽힌다)
    private void givenMarketOpen() {
        when(marketCalendarPort.isMarketOpen(any())).thenReturn(true);
    }

    private void givenLedger(Strategy strategy, CyclePosition position) {
        when(cyclePositionStore.findLatestOneByStrategyId(strategy.id())).thenReturn(Optional.of(position));
    }

    private void givenInfinitePlan(Order template) {
        when(infiniteStrategy.buildOrders(any(InfinitePosition.class), any(LocalDate.class))).thenReturn(List.of(template.toPlanned()));
    }

    private void givenStartPrice(StrategyTicker ticker, BigDecimal current, BigDecimal prevClose) {
        stubStartSnapshots(ACCOUNT_REF, Map.of(ticker, new PriceSnapshot(current, prevClose)));
    }

    private void givenConfirmedClose(StrategyTicker ticker, BigDecimal close) {
        lenient().when(marketData.confirmedBars(anyCollection(), any(LocalDate.class))).thenReturn(bars(Map.of(ticker, close)));
    }

    private void givenNoExecutions() {
        lenient().when(tossExecutionPort.getExecutions(any(), any(), any(), eq(ACCOUNT_REF))).thenReturn(List.of());
    }

    // 접수(placeClose) 뒤 같은 사이클의 당일 접수 주문(findPlacedByCycleAndDate stub)을 DB 재조립 입력(findByStrategyId)으로 노출해 리포트까지 이어 실행한다
    private void placeAndReport(List<BatchContext> contexts, LocalDate tradeDate) throws InterruptedException {
        service.placeClose(contexts, tradeDate);
        for (BatchContext ctx : contexts) {
            // leg 없는 픽스처 주문(UNKNOWN_LEG)은 수동 보정 행으로 취급돼 리포트에서 빠지므로 leg를 붙인다
            List<Order> placed = orderStore.findPlacedByCycleAndDate(ctx.currentCycle().id(), tradeDate).stream()
                    .map(o -> o.isStrategyOrder() ? o : o.withLeg("TEST_REPORT")).toList();
            if (!placed.isEmpty()) lenient().when(orderStore.findCurrentLedgerOrders(ctx.strategy().id(), tradeDate)).thenReturn(placed);
        }
        service.reportClose(contexts, tradeDate, true, true);
    }

    // 접수(placeClose) 뒤 접수 완료 주문(externalOrderId 보유)을 DB 재조립 입력(findByStrategyId)으로 stub해 리포트까지 이어 실행한다
    private void placeAndReportSubmitted(List<BatchContext> contexts, LocalDate tradeDate) throws InterruptedException {
        service.placeClose(contexts, tradeDate);
        for (BatchContext ctx : contexts) {
            Order submitted = anOrder()
                    .accountId(ctx.account().id())
                    .strategyCycleId(ctx.currentCycle().id())
                    .tradeDate(tradeDate)
                    .ticker(ctx.strategy().ticker())
                    .quantity(BigDecimal.valueOf(1))
                    .price(PRICE)
                    .status(OrderStatus.PLACED)
                    .externalOrderId("ORD-001")
                    .build()
                    .withLeg("TEST_REPORT");
            lenient().when(orderStore.findCurrentLedgerOrders(ctx.strategy().id(), tradeDate)).thenReturn(List.of(submitted));
        }
        service.reportClose(contexts, tradeDate, true, true);
    }

    // 후보 수집(락 밖) 이후 같은 사이클에 다른 경로가 같은 슬롯을 저장했으면 배치는 다시 저장하지 않고 그 주문을 접수한다
    @Test
    void execute_slotSavedByManualAfterCandidateCollection_skipsDuplicateSaveButPlaces() throws InterruptedException {
        BigDecimal startPrice = new BigDecimal("20.00");
        Order template = template().price(startPrice).build().withLeg("TEST_NORMAL_BUY");
        UUID manualId = UUID.randomUUID();
        Order manualSaved = savedOrder(STRATEGY_CYCLE).id(manualId).price(startPrice).build().withLeg("TEST_NORMAL_BUY");

        givenStartPrice(StrategyTicker.SOXL, startPrice, new BigDecimal("19.00"));
        lenient().when(tossPricePort.currentPrices(eq(ACCOUNT_REF), anyCollection()))
                .thenReturn(Map.of(StrategyTicker.SOXL, startPrice));
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        givenMarketOpen();
        givenLedger(STRATEGY, NORMAL_HISTORY);
        givenInfinitePlan(template);
        // 1번째(후보 수집)=빈 목록, 2번째(락 안 저장 직전 재검사)=수동 실행이 그 사이 저장한 같은 슬롯
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any(LocalDate.class)))
                .thenReturn(List.of(), List.of(manualSaved));
        when(orderStore.findPlannedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any(LocalDate.class)))
                .thenReturn(List.of(manualSaved));
        when(brokerOrderPort.place(any(), eq(ACCOUNT_REF))).thenReturn(brokerResult("ORD-M"));
        givenNoExecutions();

        service.placeClose(List.of(CONTEXT), TODAY);

        verify(orderStore, never()).saveAll(anyList());
        verify(orderStore).markPlaced(eq(manualId), eq("ORD-M"));
    }

    @Test
    void execute_normalFlow_allPortsCalledInOrder() throws InterruptedException {
        BigDecimal startPrice = new BigDecimal("20.00"); // 시작가 (Phase A, 04:00 KST)
        BigDecimal prevClose = new BigDecimal("19.00");  // 전일종가
        // PRICE = "22.00" — 종가 (PostClose 이후)

        Order template = template().price(startPrice).build().withLeg("TEST_NORMAL_BUY");
        UUID plannedId = UUID.randomUUID();
        Order planned = savedOrder(STRATEGY_CYCLE).id(plannedId).price(startPrice).build();
        Order placedOrder = template().price(startPrice).status(OrderStatus.PLACED).externalOrderId("ORD-001").build();

        givenStartPrice(StrategyTicker.SOXL, startPrice, prevClose); // 시작가+전일종가
        givenConfirmedClose(StrategyTicker.SOXL, PRICE); // 종가
        givenMarketOpen();
        givenLedger(STRATEGY, NORMAL_HISTORY);
        givenInfinitePlan(template);
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any(LocalDate.class)))
                .thenReturn(List.of()); // 오늘 주문 없음 → 신규 계산
        when(orderStore.findPlannedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any(LocalDate.class)))
                .thenReturn(List.of(planned));
        when(brokerOrderPort.place(any(), eq(ACCOUNT_REF))).thenReturn(brokerResult(placedOrder.externalOrderId()));
        givenNoExecutions();
        // 배정~PLANNED 저장이 계좌 예산 락 안에서 끝나야 한다 — 재캡과 live 여유분 이중 사용 방지
        AtomicBoolean held = trackLockHeld(budgetLock);
        AtomicBoolean savedInLock = new AtomicBoolean();
        doAnswer(invocation -> {
            savedInLock.set(held.get());
            return null;
        }).when(orderStore).saveAll(anyList());

        placeAndReportSubmitted(List.of(CONTEXT), TODAY);

        assertThat(savedInLock).isTrue();
        verify(marketCalendarPort).isMarketOpen(any());
        verify(cyclePositionStore, times(2)).findLatestOneByStrategyId(STRATEGY.id()); // 계획 + 리포트 잔고 재조립 각 1회
        verify(marketData).closesBefore(anyCollection(), any(LocalDate.class)); // 전일종가(Phase A) 1회
        verify(tossPricePort).currentPrices(eq(ACCOUNT_REF), anyCollection()); // 현재가는 배치당 1회 — 접수도 이 가격을 쓴다
        verify(marketData).confirmedBars(anyCollection(), any(LocalDate.class));         // 종가(PostClose) 1회
        verify(orderStore).saveAll(anyList());
        verify(orderStore, atLeastOnce()).findPlannedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any());
        verify(brokerOrderPort).place(any(), eq(ACCOUNT_REF));
        verify(orderStore).markPlaced(eq(plannedId), eq("ORD-001"));
        verify(tossExecutionPort).getExecutions(any(), any(), any(), eq(ACCOUNT_REF));
        // 종가(PRICE="22.00")가 저장되어야 함 — 시작가("20.00")가 저장되면 버그
        verify(cyclePositionStore).save(argThat(h -> h.closingPrice() != null
                && h.closingPrice().compareTo(PRICE) == 0));
        verify(eventPublisher).publishEvent(argThat((Object event) ->
                event instanceof TradingReportReadyEvent e
                        && e.userId().equals(USER.userId()) && e.accountId().equals(ACCOUNT.id())));
    }

    @Test
    void executeBatch_todayOrdersExist_skipsPlanningAndProceedsToToss() throws InterruptedException {
        // 이전 실행(재개 등)으로 이미 PLANNED 주문이 존재 → 재계산 skip, Toss 접수만 수행
        Order alreadyPlanned = savedOrder(STRATEGY_CYCLE).price(PRICE).build();
        Order placedOrder = template().price(PRICE).status(OrderStatus.PLACED).externalOrderId("ORD-001").build();

        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        givenMarketOpen();
        givenLedger(STRATEGY, NORMAL_HISTORY);
        // 오늘 이미 PLANNED 주문 존재 → planAndSaveOrders에서 재계산 skip
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any())).thenReturn(List.of(alreadyPlanned));
        when(orderStore.findPlannedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any())).thenReturn(List.of(alreadyPlanned));
        lenient().when(orderStore.findPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any())).thenReturn(List.of()); // 장 개시 스케쥴러 선접수 없음
        when(brokerOrderPort.place(any(), eq(ACCOUNT_REF))).thenReturn(brokerResult(placedOrder.externalOrderId()));
        givenNoExecutions();

        placeAndReportSubmitted(List.of(CONTEXT), TODAY);

        // 재계산 없음 — saveAll 미호출
        verify(orderStore, never()).saveAll(any());
        // Toss 접수는 정상 수행
        verify(brokerOrderPort).place(any(), eq(ACCOUNT_REF));
        verify(tossExecutionPort).getExecutions(any(), any(), any(), eq(ACCOUNT_REF));
    }

    // 같은 계좌 전략은 Strategy.PLACEMENT_ORDER(유형 → 등록순)대로 차례로 접수한다 — 입력 순서와 무관
    @Test
    void placeClose_sameAccount_placesInPlacementOrder() throws InterruptedException {
        SameAccountPair pair = stubSameAccountPair(OrderTiming.AT_CLOSE);
        when(brokerOrderPort.place(any(), eq(ACCOUNT_REF))).thenReturn(brokerResult("ORD-001"));

        service.placeClose(pair.contextsLaterFirst(), TODAY);

        InOrder inOrder = inOrder(brokerOrderPort);
        inOrder.verify(brokerOrderPort).place(argThat(i -> i.ticker() == StrategyTicker.SOXL), eq(ACCOUNT_REF));
        inOrder.verify(brokerOrderPort).place(argThat(i -> i.ticker() == StrategyTicker.TQQQ), eq(ACCOUNT_REF));
    }

    // 병렬 모드(계좌당 상한 2)에서도 같은 계좌 두 전략의 접수는 겹치지 않는다 — 계좌당 태스크 1개 구조의 회귀 가드.
    // 겹침 여부를 타이밍으로 재지 않고 접수 스레드로 판정한다: 러너는 태스크마다 새 가상 스레드를 쓰므로
    // 전략별 태스크로 되돌리면 두 접수가 서로 다른 스레드에서 일어나 반드시 실패한다
    @Test
    void placeClose_parallelRunner_sameAccountPlacementsNeverOverlap() throws InterruptedException {
        SameAccountPair pair = stubSameAccountPair(OrderTiming.AT_CLOSE);
        Set<Thread> placingThreads = ConcurrentHashMap.newKeySet(); // 접수를 수행한 스레드
        AtomicInteger inFlight = new AtomicInteger();               // 진행 중인 접수 수
        AtomicInteger maxInFlight = new AtomicInteger();            // 관측된 최대 동시 접수 수
        when(brokerOrderPort.place(any(), eq(ACCOUNT_REF))).thenAnswer(invocation -> {
            placingThreads.add(Thread.currentThread());
            maxInFlight.accumulateAndGet(inFlight.incrementAndGet(), Math::max);
            try {
                return brokerResult("ORD-001");
            } finally {
                inFlight.decrementAndGet();
            }
        });

        serviceWith.apply(new TradingParallelRunner(2)).placeClose(pair.contextsLaterFirst(), TODAY);

        verify(brokerOrderPort, times(2)).place(any(), eq(ACCOUNT_REF));
        assertThat(placingThreads).hasSize(1);
        assertThat(maxInFlight.get()).isEqualTo(1);
        InOrder inOrder = inOrder(brokerOrderPort);
        inOrder.verify(brokerOrderPort).place(argThat(i -> i.ticker() == StrategyTicker.SOXL), eq(ACCOUNT_REF));
        inOrder.verify(brokerOrderPort).place(argThat(i -> i.ticker() == StrategyTicker.TQQQ), eq(ACCOUNT_REF));
    }

    // 개장 접수도 입력 순서와 무관하게 같은 계좌의 AT_OPEN 주문을 Strategy.PLACEMENT_ORDER대로 접수한다
    @Test
    void placeOpen_sameAccount_placesInPlacementOrder() throws InterruptedException {
        SameAccountPair pair = stubSameAccountPair(OrderTiming.AT_OPEN);
        when(orderStore.findAtOpenPlannedByCycleAndDate(eq(pair.earlierCycle().id()), any())).thenReturn(List.of(pair.earlierPlanned()));
        when(orderStore.findAtOpenPlannedByCycleAndDate(eq(pair.laterCycle().id()), any())).thenReturn(List.of(pair.laterPlanned()));
        when(brokerOrderPort.place(any(), eq(ACCOUNT_REF))).thenReturn(brokerResult("ORD-001"));

        service.placeOpen(pair.contextsLaterFirst(), OPEN_TRADE_DATE);

        InOrder inOrder = inOrder(brokerOrderPort);
        inOrder.verify(brokerOrderPort).place(argThat(i -> i.ticker() == StrategyTicker.SOXL), eq(ACCOUNT_REF));
        inOrder.verify(brokerOrderPort).place(argThat(i -> i.ticker() == StrategyTicker.TQQQ), eq(ACCOUNT_REF));
    }

    // 같은 계좌·같은 유형(INFINITE) 두 전략 — 등록순 앞(earlier, SOXL)과 뒤(later, TQQQ), 각자 오늘 PLANNED 주문 1건 보유
    private record SameAccountPair(Strategy earlier, StrategyCycle earlierCycle, Order earlierPlanned,
                                   Strategy later, StrategyCycle laterCycle, Order laterPlanned) {
        // 입력은 일부러 뒤 전략부터 — 접수 순서가 입력 순서가 아니라 PLACEMENT_ORDER임을 보인다
        List<BatchContext> contextsLaterFirst() {
            return List.of(new BatchContext(later, laterCycle, ACCOUNT, USER), new BatchContext(earlier, earlierCycle, ACCOUNT, USER));
        }
    }

    // 오늘 이미 PLANNED 주문이 있어 재계산 없이 접수만 하도록 stub한다
    private SameAccountPair stubSameAccountPair(OrderTiming timing) {
        Strategy earlier = aStrategy().id(new UUID(0, 1)).accountId(ACCOUNT.id()).ticker(StrategyTicker.SOXL).build();
        Strategy later = aStrategy().id(new UUID(0, 2)).accountId(ACCOUNT.id()).ticker(StrategyTicker.TQQQ).build();
        StrategyCycle earlierCycle = cycleOf(earlier, "1000.00");
        StrategyCycle laterCycle = cycleOf(later, "1000.00");
        Order earlierPlanned = savedOrder(earlierCycle).timing(timing).ticker(StrategyTicker.SOXL).price(PRICE).build();
        Order laterPlanned = savedOrder(laterCycle).timing(timing).ticker(StrategyTicker.TQQQ).price(PRICE).build();

        stubStartSnapshots(ACCOUNT_REF, Map.of(StrategyTicker.SOXL, new PriceSnapshot(PRICE, PRICE), StrategyTicker.TQQQ, new PriceSnapshot(PRICE, PRICE)));
        givenMarketOpen();
        lenient().when(cyclePositionStore.findLatestOneByStrategyId(earlier.id())).thenReturn(Optional.of(positionOf(earlierCycle, "1000.00", new BigDecimal("20.00"))));
        lenient().when(cyclePositionStore.findLatestOneByStrategyId(later.id())).thenReturn(Optional.of(positionOf(laterCycle, "1000.00", new BigDecimal("20.00"))));
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(earlierCycle.id()), any())).thenReturn(List.of(earlierPlanned));
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(laterCycle.id()), any())).thenReturn(List.of(laterPlanned));
        lenient().when(orderStore.findPlannedByCycleAndDate(eq(earlierCycle.id()), any())).thenReturn(List.of(earlierPlanned));
        lenient().when(orderStore.findPlannedByCycleAndDate(eq(laterCycle.id()), any())).thenReturn(List.of(laterPlanned));
        lenient().when(orderStore.findPlacedByCycleAndDate(any(), any())).thenReturn(List.of());
        return new SameAccountPair(earlier, earlierCycle, earlierPlanned, later, laterCycle, laterPlanned);
    }

    @Test
    void execute_marketClosed_notifiesAndSkipsTrading() throws InterruptedException {
        // 휴장 확인이 executeBatch() 최상단으로 이동 → 가격 조회 전 조기 반환
        when(marketCalendarPort.isMarketOpen(any())).thenReturn(false);

        service.placeClose(List.of(CONTEXT), TODAY);

        verify(marketCalendarPort).isMarketOpen(any());
        verify(eventPublisher).publishEvent(new MarketHolidayEvent());
        verify(tossPricePort, never()).currentPrices(any(), any()); // 휴장 시 Toss 가격 조회 생략
        verify(cyclePositionStore, never()).findLatestOneByStrategyId(any());
        verify(orderStore, never()).saveAll(any());
        verify(eventPublisher, never()).publishEvent(any(TradingReportReadyEvent.class));
    }

    @Test
    void execute_withBuyExecution_savesPostTradeBalanceAndNotifiesPostTradeSnapshot() throws InterruptedException {
        // 0회차(holdings=0) → 1주 매수 체결 → 이력: holdings=1, avgPrice=체결가 / 알림: 보유 1주
        BigDecimal startPrice = new BigDecimal("20.00");
        BigDecimal closingPrice = new BigDecimal("22.00"); // PRICE
        BigDecimal executionPrice = new BigDecimal("20.50"); // LOC 체결가 (개장가~종가 사이)
        BigDecimal executionAmount = new BigDecimal("20.50"); // 1주 × $20.50

        Order template = template().price(startPrice).build().withLeg("TEST_FRESH_BUY");
        UUID plannedId = UUID.randomUUID();
        Order planned = savedOrder(STRATEGY_CYCLE).id(plannedId).price(startPrice).build();
        Order placedOrder = template().price(startPrice).status(OrderStatus.PLACED).externalOrderId("ORD-001").build();
        Execution buyExecution = new Execution(LocalDate.now(FIXED), StrategyTicker.SOXL,
                OrderDirection.BUY, 1, executionPrice, executionAmount, "ORD-001");

        givenStartPrice(StrategyTicker.SOXL, startPrice, new BigDecimal("19.00")); // 시작가+전일종가
        givenConfirmedClose(StrategyTicker.SOXL, closingPrice); // 종가
        givenMarketOpen();
        givenLedger(STRATEGY, FRESH_HISTORY); // holdings=0
        givenInfinitePlan(template);
        when(orderStore.findPlannedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any(LocalDate.class)))
                .thenReturn(List.of(planned));
        when(brokerOrderPort.place(any(), eq(ACCOUNT_REF))).thenReturn(brokerResult(placedOrder.externalOrderId()));
        lenient().when(tossExecutionPort.getExecutions(any(), any(), any(), eq(ACCOUNT_REF)))
                .thenReturn(List.of(buyExecution));

        placeAndReportSubmitted(List.of(CONTEXT), TODAY);

        // 이력: holdings=1, avgPrice=체결가, closingPrice=종가 저장 (버그 #2 수정 검증)
        verify(cyclePositionStore).save(argThat(h ->
                h.holdings().compareTo(BigDecimal.valueOf(1)) == 0
                && h.avgPrice() != null && h.avgPrice().compareTo(executionPrice) == 0
                && h.closingPrice() != null && h.closingPrice().compareTo(closingPrice) == 0));
        // 알림: 보유 1주 (pre-trade 0주 아님) (버그 #1 수정 검증)
        verify(eventPublisher).publishEvent(argThat((Object event) ->
                event instanceof TradingReportReadyEvent e
                        && e.userId().equals(USER.userId()) && e.accountId().equals(ACCOUNT.id())));
    }

    // ── placeOpen 테스트 ────────────────────────────────────────────────

    @Test
    void placeOpen_savesAllOrdersAndPlacesSellsOnly() throws InterruptedException {
        // AT_OPEN SELL 주문은 개장 시 선접수. AT_CLOSE BUY는 stale-cap 방지를 위해 마감 스케쥴러 전담이라
        // 전략 계산 결과에 섞여 있어도 개장 경로에서는 저장 대상에서 제외돼야 한다 (회귀 가드).
        BigDecimal prevClose = new BigDecimal("19.00");
        Order buyTemplate  = template().price(new BigDecimal("20.00")).build().withLeg("TEST_CLOSE_BUY");
        Order sellTemplate = template().timing(OrderTiming.AT_OPEN).direction(OrderDirection.SELL).price(new BigDecimal("25.00")).build()
                .withLeg("TEST_OPEN_SELL");

        UUID sellPlannedId = UUID.randomUUID();
        Order sellPlanned = savedOrder(STRATEGY_CYCLE).id(sellPlannedId).timing(OrderTiming.AT_OPEN).direction(OrderDirection.SELL)
                .price(new BigDecimal("25.00")).build();
        Order sellPlacedToss = template().timing(OrderTiming.AT_OPEN).direction(OrderDirection.SELL).price(new BigDecimal("25.00"))
                .status(OrderStatus.PLACED).externalOrderId("ORD-SELL-001").build();

        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, PRICE, prevClose);
        givenLedger(STRATEGY, NORMAL_HISTORY);
        when(cyclePositionStore.findLatestOne(STRATEGY_CYCLE.id())).thenReturn(Optional.of(NORMAL_HISTORY)); // 저장 직전 매도 수량 판정이 읽는 원장
        when(infiniteStrategy.buildOrders(any(InfinitePosition.class), any(LocalDate.class)))
                .thenReturn(List.of(buyTemplate.toPlanned(), sellTemplate.toPlanned()));
        // 저장 후 AT_OPEN PLANNED 조회
        when(orderStore.findAtOpenPlannedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any()))
                .thenReturn(List.of(sellPlanned)); // AT_OPEN SELL만 반환 — placement 필터로 선접수 대상 결정
        when(brokerOrderPort.place(any(), eq(ACCOUNT_REF))).thenReturn(brokerResult(sellPlacedToss.externalOrderId()));

        service.placeOpen(List.of(CONTEXT), OPEN_TRADE_DATE);

        // AT_OPEN SELL만 저장 — 후보에 섞여 있던 AT_CLOSE BUY는 개장 경로에서 제외돼야 한다
        verify(orderStore).saveAll(argThat(saved -> saved.size() == 1
                && saved.getFirst().timing() == OrderTiming.AT_OPEN
                && saved.getFirst().direction() == OrderDirection.SELL));
        // SELL만 Toss 접수
        verify(brokerOrderPort).place(eq(instructionOf(sellPlanned)), eq(ACCOUNT_REF));
        verify(orderStore).markPlaced(eq(sellPlannedId), eq("ORD-SELL-001"));
        // 잔고 충분하므로 사용자 알람 없음
        verify(eventPublisher, never()).publishEvent(any(InsufficientBalanceEvent.class));
    }

    @Test
    void placeOpen_existingAtCloseBuy_doesNotBlockMissingAtOpenSell() throws InterruptedException {
        // 기존 AT_CLOSE BUY는 반대 timing/direction 슬롯인 AT_OPEN SELL 생성을 막지 않는다.
        UUID sellPlannedId = UUID.randomUUID();
        Order existingBuy = savedOrder(STRATEGY_CYCLE).price(new BigDecimal("20.00")).build();
        Order sellTemplate = template().timing(OrderTiming.AT_OPEN).direction(OrderDirection.SELL).price(new BigDecimal("25.00")).build()
                .withLeg("TEST_OPEN_SELL");
        Order sellPlanned = savedOrder(STRATEGY_CYCLE).id(sellPlannedId).timing(OrderTiming.AT_OPEN).direction(OrderDirection.SELL)
                .price(new BigDecimal("25.00")).build();
        Order sellPlacedToss = template().timing(OrderTiming.AT_OPEN).direction(OrderDirection.SELL).price(new BigDecimal("25.00"))
                .status(OrderStatus.PLACED).externalOrderId("ORD-SELL-002").build();

        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, PRICE, new BigDecimal("19.00"));
        givenLedger(STRATEGY, NORMAL_HISTORY);
        givenInfinitePlan(sellTemplate);
        when(cyclePositionStore.findLatestOne(STRATEGY_CYCLE.id())).thenReturn(Optional.of(NORMAL_HISTORY)); // 저장 직전 매도 수량 판정이 읽는 원장
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any()))
                .thenReturn(List.of(existingBuy));
        when(orderStore.findAtOpenPlannedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any()))
                .thenReturn(List.of(sellPlanned));
        when(brokerOrderPort.place(any(), eq(ACCOUNT_REF))).thenReturn(brokerResult(sellPlacedToss.externalOrderId()));

        service.placeOpen(List.of(CONTEXT), OPEN_TRADE_DATE);

        verify(orderStore).saveAll(argThat(saved -> saved.size() == 1
                && saved.getFirst().timing() == OrderTiming.AT_OPEN
                && saved.getFirst().direction() == OrderDirection.SELL));
        verify(brokerOrderPort).place(eq(instructionOf(sellPlanned)), eq(ACCOUNT_REF));
        verify(orderStore).markPlaced(eq(sellPlannedId), eq("ORD-SELL-002"));
    }

    @Test
    void placeOpen_insufficientBalance_notifiesUserAndSkipsSave() throws InterruptedException {
        // 매수 금액 초과 → 전략 원장 부족 → 사용자 알람, 저장 건너뜀
        // AT_CLOSE는 이제 개장 스케쥴러에서 생성되지 않음(close 전담) — AT_OPEN BUY로 대체
        BigDecimal prevClose = new BigDecimal("19.00");
        Order bigBuy = anOrder()
                .id(null)
                .accountId(null)
                .strategyCycleId(null)
                .tradeDate(LocalDate.now(FIXED))
                .timing(OrderTiming.AT_OPEN)
                .quantity(BigDecimal.valueOf(100))
                .price(new BigDecimal("500.00")) // 50,000 >> deposit=10
                .build().withLeg("TEST_BIG_BUY");

        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, new BigDecimal("500.00"), prevClose);
        givenLedger(STRATEGY, LOW_HISTORY);
        when(cyclePositionStore.findLatestOne(STRATEGY_CYCLE.id())).thenReturn(Optional.of(LOW_HISTORY)); // 원장 deposit=10
        givenInfinitePlan(bigBuy);
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any()))
                .thenReturn(List.of());
        // 원장 부족: BUY $50,000 > 전략 원장

        service.placeOpen(List.of(CONTEXT), OPEN_TRADE_DATE);

        // 예수금 부족 — 사용자 알람 발송
        verify(eventPublisher).publishEvent(new InsufficientBalanceEvent(USER.userId(), ACCOUNT.id(), ACCOUNT.nickname(), StrategyTicker.SOXL, StrategyType.INFINITE, 0, false, OrderDirection.BUY));
        // 저장 건너뜀
        verify(orderStore, never()).saveAll(any());
        // AT_OPEN 접수 단계 자체도 진입하지 않음
        verify(orderStore, never()).findAtOpenPlannedByCycleAndDate(any(), any());
        verify(brokerOrderPort, never()).place(any(), any());
    }

    @Test
    void sellApprovedWithoutSellableCheck() throws InterruptedException {
        BigDecimal prevClose = new BigDecimal("19.00");
        // 원장 보유(10주) 전량 SELL — 증권사 판매가능수량 조회 없이 저장된다(증권사가 거절하면 접수 단계에서 처리)
        Order bigSell = anOrder()
                .id(null)
                .accountId(null)
                .strategyCycleId(null)
                .tradeDate(LocalDate.now(FIXED))
                .timing(OrderTiming.AT_OPEN)
                .direction(OrderDirection.SELL)
                .quantity(BigDecimal.valueOf(10))
                .price(new BigDecimal("22.00"))
                .build().withLeg("TEST_BIG_SELL");

        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, PRICE, prevClose);
        givenLedger(STRATEGY, NORMAL_HISTORY);
        givenInfinitePlan(bigSell);
        when(cyclePositionStore.findLatestOne(STRATEGY_CYCLE.id())).thenReturn(Optional.of(NORMAL_HISTORY)); // 저장 직전 매도 수량 판정이 읽는 원장
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any()))
                .thenReturn(List.of());

        service.placeOpen(List.of(CONTEXT), OPEN_TRADE_DATE);

        verify(orderStore).saveAll(argThat(saved -> saved.size() == 1 && saved.getFirst().direction() == OrderDirection.SELL));
        verify(eventPublisher, never()).publishEvent(any(InsufficientBalanceEvent.class));
        verifyNoInteractions(sellableQuantityPort);
    }

    @Test
    void placeOpen_saveFailureWithoutExistingOrders_skipsAtOpenPlacement() throws InterruptedException {
        RuntimeException saveFailure = new RuntimeException("save failed");
        Order sell = template().timing(OrderTiming.AT_OPEN).direction(OrderDirection.SELL)
                .price(new BigDecimal("25.00")).build().withLeg("TEST_OPEN_SELL");

        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, PRICE, new BigDecimal("19.00"));
        givenLedger(STRATEGY, NORMAL_HISTORY);
        givenInfinitePlan(sell);
        when(cyclePositionStore.findLatestOne(STRATEGY_CYCLE.id())).thenReturn(Optional.of(NORMAL_HISTORY)); // 저장 직전 매도 수량 판정이 읽는 원장
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any()))
                .thenReturn(List.of());
        doThrow(saveFailure).when(orderStore).saveAll(anyList());

        service.placeOpen(List.of(CONTEXT), OPEN_TRADE_DATE);

        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingErrorEvent tee
                && tee.message().equals(saveFailure.getMessage())));
        verify(orderStore, never()).findAtOpenPlannedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any());
        verify(brokerOrderPort, never()).place(any(), any());
    }

    @Test
    void placeOpen_cappedBuyExceedsBudget_savesOnlyApprovedSell() throws InterruptedException {
        // AT_CLOSE는 이제 개장 스케쥴러에서 생성되지 않음(close 전담) — AT_OPEN BUY로 대체
        Order originalBuy = template().timing(OrderTiming.AT_OPEN).price(new BigDecimal("60.00")).build().withLeg("TEST_ORIGINAL_BUY");
        Order sell = template().timing(OrderTiming.AT_OPEN).direction(OrderDirection.SELL)
                .price(new BigDecimal("45.00")).build().withLeg("TEST_OPEN_SELL");
        Order cappedBuy = anOrder()
                .id(null)
                .accountId(null)
                .strategyCycleId(null)
                .tradeDate(LocalDate.now(FIXED))
                .timing(OrderTiming.AT_OPEN)
                .quantity(BigDecimal.valueOf(2))
                .price(new BigDecimal("52.50"))
                .build().withLeg("TEST_CAPPED_BUY");

        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, new BigDecimal("50.00"), new BigDecimal("49.00"));
        givenLedger(STRATEGY, NORMAL_HISTORY);
        when(infiniteStrategy.buildOrders(any(InfinitePosition.class), any(LocalDate.class)))
                .thenReturn(List.of(originalBuy.toPlanned(), sell.toPlanned()));
        when(infiniteStrategy.buildCappedBuyOrders(any(InfinitePosition.class), any(LocalDate.class),
                eq(List.of(originalBuy.toPlanned())), eq(new BigDecimal("52.50"))))
                .thenReturn(List.of(cappedBuy.toPlanned()));
        // 캡 적용 BUY $105 > 전략 원장 $80
        when(cyclePositionStore.findLatestOne(STRATEGY_CYCLE.id())).thenReturn(Optional.of(positionOf(STRATEGY_CYCLE, "80.00", new BigDecimal("20.00"))));

        service.placeOpen(List.of(CONTEXT), OPEN_TRADE_DATE);

        verify(orderStore).saveAll(argThat(saved -> saved.size() == 1
                && saved.getFirst().direction() == OrderDirection.SELL));
        verify(eventPublisher).publishEvent(
                new InsufficientBalanceEvent(USER.userId(), ACCOUNT.id(), ACCOUNT.nickname(), StrategyTicker.SOXL, StrategyType.INFINITE, 0, false, OrderDirection.BUY));
    }

    // 같은 계좌의 두 전략을 각자 원장으로만 판정한다 — 계좌 합산 예산이 아니라 전략별 상한이다(10-17 회귀)
    @Test
    void ledgerCapIsPerStrategyNotAccount() throws InterruptedException {
        Strategy infinite = aStrategy().accountId(ACCOUNT.id()).build();
        Strategy privacy = aStrategy().accountId(ACCOUNT.id()).type(StrategyType.PRIVACY).build();
        StrategyCycle infiniteCycle = cycleOf(infinite, "1800.00");
        StrategyCycle privacyCycle = cycleOf(privacy, "100.00");
        CyclePosition infiniteHistory = positionOf(infiniteCycle, "1800.00", new BigDecimal("20.00"));
        CyclePosition privacyHistory = positionOf(privacyCycle, "100.00", new BigDecimal("20.00"));
        PrivacyTradeBase privacyBase = new PrivacyTradeBase(
                UUID.randomUUID(), new BigDecimal("20.00"), 10, BigDecimal.ZERO, new BigDecimal("20.00"), List.of());
        Order privacyBuy = anOrder()
                .id(null)
                .accountId(null)
                .strategyCycleId(null)
                .tradeDate(LocalDate.now(FIXED))
                .orderType(OrderType.LIMIT)
                .timing(OrderTiming.AT_OPEN)
                .quantity(BigDecimal.valueOf(3))
                .price(new BigDecimal("101.44"))
                .build().withLeg("TEST_PRIVACY_BUY"); // 1주 101.44 > 원장 100.00 — 줄여도 못 산다

        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, new BigDecimal("100.00"), new BigDecimal("99.00"));
        givenLedger(infinite, infiniteHistory);
        when(cyclePositionStore.findLatestOne(infiniteCycle.id())).thenReturn(Optional.of(infiniteHistory));
        givenLedger(privacy, privacyHistory);
        when(cyclePositionStore.findLatestOne(privacyCycle.id())).thenReturn(Optional.of(privacyHistory));
        when(privacyTradePort.findTodayTrade(any())).thenReturn(Optional.of(privacyBase));
        when(infiniteStrategy.buildOrders(any(InfinitePosition.class), any(LocalDate.class)))
                .thenReturn(List.of(buyTemplate(StrategyTicker.SOXL, "90.00", OrderTiming.AT_OPEN).toPlanned()));
        when(privacyStrategy.buildOrders(any(), any(), any())).thenReturn(List.of(privacyBuy.toPlanned()));

        service.placeOpen(List.of(
                new BatchContext(privacy, privacyCycle, ACCOUNT, USER),
                new BatchContext(infinite, infiniteCycle, ACCOUNT, USER)), OPEN_TRADE_DATE);

        verify(orderStore).saveAll(argThat(saved -> saved.stream()
                .allMatch(order -> order.strategyCycleId().equals(infiniteCycle.id()))));
        verify(orderStore, never()).saveAll(argThat(saved -> saved.stream()
                .anyMatch(order -> order.strategyCycleId().equals(privacyCycle.id()))));
        // 전략 원장 부족 알림 1건 — failedCount=0, partiallyPlaced=false
        verify(eventPublisher).publishEvent(
                new InsufficientBalanceEvent(USER.userId(), ACCOUNT.id(), ACCOUNT.nickname(), StrategyTicker.SOXL, StrategyType.PRIVACY, 0, false, OrderDirection.BUY));
        verifyNoInteractions(sellableQuantityPort); // 계획 단계는 판매가능수량을 조회하지 않는다
    }

    // 접수 도중 끊긴 개장 배치의 재실행 — 사용자가 취소한 01단은 02단이 살아 있는 한 다시 만들지 않는다
    @Test
    void 개장_재실행은_접수_뒤_취소한_VR_단을_다시_저장하지_않는다() throws InterruptedException {
        Strategy vr = aStrategy().accountId(ACCOUNT.id()).type(StrategyType.VR).ticker(StrategyTicker.TQQQ).build();
        StrategyCycle vrCycle = cycleOf(vr, "1000.00");
        CyclePosition history = aCyclePosition().id(null).strategyCycleId(vrCycle.id()).deposit(new BigDecimal("1000.00"))
                .closingPrice(new BigDecimal("100.00")).avgPrice(new BigDecimal("100.00")).holdings(BigDecimal.valueOf(10)).build();
        givenMarketOpen();
        givenStartPrice(StrategyTicker.TQQQ, new BigDecimal("100.00"), new BigDecimal("95.00"));
        givenLedger(vr, history);
        when(cyclePositionStore.findFirstOne(vrCycle.id())).thenReturn(Optional.of(
                CyclePosition.cycleStartSnapshot(vrCycle.id(), new BigDecimal("1000.00"), new BigDecimal("100.00"))));
        when(strategyCycleStore.findVrDetail(vrCycle.id())).thenReturn(Optional.of(
                new StrategyCycleVrDetail(vrCycle.id(), new BigDecimal("1000.00"), 10, new BigDecimal("2500.00"), 0L)));
        when(strategyStore.findVrDetail(vrCycle.strategyVersionId())).thenReturn(Optional.of(new StrategyVrDetail(
                vrCycle.strategyVersionId(), 4, new BigDecimal("15.00"), 0, 10, 52, 26, 10, new BigDecimal("0.75"), 52, 26, new BigDecimal("0.75"))));
        when(orderStore.sumFilledBuyAmountByCycleId(vrCycle.id())).thenReturn(BigDecimal.ZERO);
        Order rung1 = vrRung(vrCycle, "VR_BUY_01", "85.00");
        Order rung2 = vrRung(vrCycle, "VR_BUY_02", "77.27");
        when(vrStrategy.buildOrders(any(VrPosition.class), eq(StrategyTicker.TQQQ), any(), any()))
                .thenReturn(List.of(rung1.toPlanned(), rung2.toPlanned()));
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(vrCycle.id()), any())).thenReturn(List.of(rung2.withPlaced("ORD-2")));
        when(orderStore.findCancelledByCycleAndDate(eq(vrCycle.id()), any())).thenReturn(List.of(rung1.withPlaced("ORD-1")));

        service.placeOpen(List.of(new BatchContext(vr, vrCycle, ACCOUNT, USER)), TODAY);

        verify(orderStore, never()).saveAll(any());
    }

    private static Order vrRung(StrategyCycle cycle, String leg, String price) {
        return anOrder().accountId(ACCOUNT.id()).strategyCycleId(cycle.id()).tradeDate(LocalDate.now(FIXED)).ticker(StrategyTicker.TQQQ)
                .orderType(OrderType.LIMIT).timing(OrderTiming.AT_OPEN).orderLeg(leg)
                .quantity(BigDecimal.ONE).price(new BigDecimal(price)).build();
    }

    // Task 4: AT_OPEN 접수 경로(placeOpen)도 AT_CLOSE 접수(placeAll)와 동일한 BUY cap 정책을 적용해야 한다.
    // 시나리오: 앞선 실행이 높은 가격에서 저장한 PLANNED BUY(90.00)가 남아 있고, 이번 배치의 현재가(80.00)로는 cap이 84.00이라 초과한다.
    // 이 staleness를 orderExecutor.placeAtOpenOrders()의 AT_OPEN 스코프 보정(capVrIfNeededAtOpen)이 잡아야 한다
    // (수정 전에는 placeGiven()이 캡 보정 없이 그대로 접수해 89.00 초과 주문이 그대로 증권사에 나갔다).
    @Test
    void placeOpen_vrLadderBuyStalePrice_appliesCapAtOpenBeforePlacing() throws InterruptedException {
        Strategy vr = aStrategy().accountId(ACCOUNT.id()).type(StrategyType.VR).ticker(StrategyTicker.TQQQ).build();
        StrategyCycle vrCycle = cycleOf(vr, "1000.00");
        CyclePosition vrHistory = aCyclePosition()
                .id(null)
                .strategyCycleId(vrCycle.id())
                .deposit(new BigDecimal("1000.00"))
                .closingPrice(new BigDecimal("100.00"))
                .avgPrice(new BigDecimal("100.00"))
                .holdings(BigDecimal.valueOf(10))
                .build();
        CyclePosition vrOpening = CyclePosition.cycleStartSnapshot(
                vrCycle.id(), new BigDecimal("1000.00"), new BigDecimal("100.00"));
        StrategyCycleVrDetail cycleVr = new StrategyCycleVrDetail(
                vrCycle.id(), new BigDecimal("1000.00"), 10, new BigDecimal("2500.00"), 0L);
        StrategyVrDetail vrDetail = new StrategyVrDetail(
                vrCycle.strategyVersionId(), 4, new BigDecimal("15.00"), 0,
                10, 52, 26, 10, new BigDecimal("0.75"), 52, 26, new BigDecimal("0.75"));

        givenMarketOpen();
        givenStartPrice(StrategyTicker.TQQQ, new BigDecimal("80.00"), new BigDecimal("95.00")); // cap=84.00
        givenLedger(vr, vrHistory);
        when(cyclePositionStore.findFirstOne(vrCycle.id())).thenReturn(Optional.of(vrOpening));
        when(strategyCycleStore.findVrDetail(vrCycle.id())).thenReturn(Optional.of(cycleVr));
        when(strategyStore.findVrDetail(vrCycle.strategyVersionId()))
                .thenReturn(Optional.of(vrDetail));
        when(orderStore.sumFilledBuyAmountByCycleId(vrCycle.id())).thenReturn(BigDecimal.ZERO);

        // 사다리 BUY 원본: 90.00 — 앞선 실행이 같은 leg를 이미 저장해 이번 계획에서는 새로 만들지 않는다
        Order originalBuy = template().ticker(StrategyTicker.TQQQ).orderType(OrderType.LIMIT).timing(OrderTiming.AT_OPEN)
                .price(new BigDecimal("90.00")).build().withLeg("TEST_VR_LADDER_BUY_STALE");
        when(vrStrategy.buildOrders(any(VrPosition.class), eq(StrategyTicker.TQQQ), any(), any()))
                .thenReturn(List.of(originalBuy.toPlanned()));

        // DB에 저장된(것으로 가정하는) PLANNED BUY — 개장 접수 전 캡 재평가 대상
        UUID staleBuyId = UUID.randomUUID();
        Order stalePlanned = savedOrder(vrCycle).id(staleBuyId).ticker(StrategyTicker.TQQQ).orderType(OrderType.LIMIT).timing(OrderTiming.AT_OPEN).price(new BigDecimal("90.00")).build().withLeg("TEST_VR_LADDER_BUY_STALE");
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(vrCycle.id()), any())).thenReturn(List.of(stalePlanned));

        // AT_OPEN 스코프 보정(capVrIfNeededAtOpen)의 재산정 결과 — cap(84.00)로 재산정된 사다리
        Order cappedTemplate = anOrder()
                .id(null)
                .accountId(null)
                .strategyCycleId(null)
                .tradeDate(LocalDate.now(FIXED))
                .ticker(StrategyTicker.TQQQ)
                .orderType(OrderType.LIMIT)
                .timing(OrderTiming.AT_OPEN)
                .quantity(BigDecimal.valueOf(2))
                .price(new BigDecimal("84.00"))
                .build()
                .withLeg("TEST_VR_LADDER_BUY_STALE");
        when(vrStrategy.buildCappedBuyOrders(any(VrPosition.class), eq(StrategyTicker.TQQQ), any(LocalDate.class), eq(new BigDecimal("84.00"))))
                .thenReturn(List.of(cappedTemplate.toPlanned()));

        UUID cappedOrderId = UUID.randomUUID();
        Order cappedPlanned = anOrder()
                .id(cappedOrderId)
                .accountId(ACCOUNT.id())
                .strategyCycleId(vrCycle.id())
                .tradeDate(LocalDate.now(FIXED))
                .ticker(StrategyTicker.TQQQ)
                .orderType(OrderType.LIMIT)
                .timing(OrderTiming.AT_OPEN)
                .quantity(BigDecimal.valueOf(2))
                .price(new BigDecimal("84.00"))
                .build();
        // 재캡 총액(84×2=168)이 원본(90)보다 커서 capIfNeeded가 2회 조회한다 — 1차(원장 예산 요청)·2차(원장 예산으로 반영)는
        // stale 90.00 주문, 3번째 조회(보정 이후 접수 대상)는 capped 84.00 주문
        when(orderStore.findAtOpenPlannedByCycleAndDate(eq(vrCycle.id()), any()))
                .thenReturn(List.of(stalePlanned))
                .thenReturn(List.of(stalePlanned))
                .thenReturn(List.of(cappedPlanned));
        when(brokerOrderPort.place(eq(instructionOf(cappedPlanned)), eq(ACCOUNT_REF))).thenReturn(brokerResult("ORD-VR-OPEN-CAP"));

        service.placeOpen(List.of(new BatchContext(vr, vrCycle, ACCOUNT, USER)), OPEN_TRADE_DATE);

        // 접수 전 AT_OPEN 스코프 캡 재산정이 새 cap(84.00)으로 호출됐는지 확인 — stale 90.00 주문을 잡아낸 증거
        // 계획 1회 + 접수(총액 증가라 원장 예산 요청 1차·반영 2차) 2회 재산정
        verify(vrStrategy, times(3)).buildCappedBuyOrders(any(VrPosition.class), eq(StrategyTicker.TQQQ), any(LocalDate.class), eq(new BigDecimal("84.00")));
        verify(tossPricePort).currentPrices(eq(ACCOUNT_REF), anyCollection()); // 접수 직전 재조회 없음
        // stale 주문은 CANCELLED
        verify(orderStore).cancelPlanned(staleBuyId);
        // 계획은 새 주문을 만들지 않고, 접수 재캡이 보정 주문을 한 번 저장한다
        verify(orderStore).saveAll(anyList());
        // 최종 접수는 반드시 보정된(84.00) 주문으로 수행 — stale 90.00 주문은 접수되지 않음
        verify(brokerOrderPort).place(eq(instructionOf(cappedPlanned)), eq(ACCOUNT_REF));
        verify(brokerOrderPort, never()).place(eq(instructionOf(stalePlanned)), any());
        verify(orderStore).markPlaced(eq(cappedOrderId), eq("ORD-VR-OPEN-CAP"));
    }

    @Test
    void placeOpen_noSellOrders_skipsTossPlace() throws InterruptedException {
        // 후반 최종회차 등 SELL 없음 — Toss 접수 0건 (정상)
        // AT_CLOSE는 이제 개장 스케쥴러에서 생성되지 않음(close 전담) — AT_OPEN BUY만 있는 시나리오로 대체
        BigDecimal prevClose = new BigDecimal("19.00");
        Order buyTemplate = template().timing(OrderTiming.AT_OPEN).price(new BigDecimal("20.00")).build().withLeg("TEST_OPEN_BUY");

        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, PRICE, prevClose);
        givenLedger(STRATEGY, NORMAL_HISTORY);
        givenInfinitePlan(buyTemplate);
        // findAtOpenPlannedByCycleAndDate 미스텁 → Mockito 기본값 빈 목록 → Toss 접수 없음

        service.placeOpen(List.of(CONTEXT), OPEN_TRADE_DATE);

        verify(orderStore).saveAll(anyList());
        verify(brokerOrderPort, never()).place(any(), any());
    }

    // ── DCA 개장 주문 ──────────────────────────────────────────────────────

    // 기존 PLANNED DCA 주문이 있는 DCA 컨텍스트 준비 — 판정은 이미 끝난 상태라 배치는 접수 경로만 탄다
    private BatchContext dcaContext(TradingAccount account) {
        Strategy dca = aStrategy().accountId(account.id()).type(StrategyType.DCA).build();
        StrategyCycle cycle = aStrategyCycle()
                .strategyId(dca.id())
                .strategyVersionId(STRATEGY_VERSION_ID)
                .startAmount(new BigDecimal("1000.00"))
                .startDate(LocalDate.now(FIXED).minusDays(1))
                .build();
        givenLedger(dca, NORMAL_HISTORY);
        Order planned = anOrder()
                .accountId(account.id())
                .strategyCycleId(cycle.id())
                .tradeDate(LocalDate.now(FIXED))
                .orderType(OrderType.MOO)
                .timing(OrderTiming.AT_OPEN)
                .quantity(BigDecimal.valueOf(1))
                .price(new BigDecimal("22.00"))
                .build().withLeg("DCA_BUY");
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(cycle.id()), any())).thenReturn(List.of(planned));
        // 개장 후 PLANNED 주문 한 번 조회
        when(orderStore.findAtOpenPlannedByCycleAndDate(eq(cycle.id()), any())).thenReturn(List.of(planned));
        return new BatchContext(dca, cycle, account, USER);
    }

    private void stubOpenBatchBasics(BrokerAccountRef ref) {
        givenMarketOpen();
        stubStartSnapshots(ref, Map.of(StrategyTicker.SOXL, new PriceSnapshot(PRICE, PRICE)));
        lenient().when(tossPricePort.currentPrices(eq(ref), anyCollection())).thenReturn(Map.of(StrategyTicker.SOXL, PRICE));
        when(brokerOrderPort.place(any(), eq(ref))).thenReturn(brokerResult("ORD-DCA"));
    }

    @ParameterizedTest
    @EnumSource(value = Broker.class, names = {"TOSS", "MERITZ", "MOCK"})
    void stock_dca_moo_is_placed_after_market_open_notification(Broker broker) throws InterruptedException {
        TradingAccount base = TradingFixtures.tossTradingAccount(UUID.randomUUID(), UUID.randomUUID());
        BrokerAccountRef b = base.brokerRef();
        // 증권사만 바꾼 계좌 — 개장 대기 후 접수 순서가 증권사와 무관한지 확인
        TradingAccount account = new TradingAccount(base.id(), base.userId(), base.nickname(),
                new BrokerAccountRef(b.id(), b.appKey(), b.secretKey(), b.accountNo(), b.brokerAccountCode(), broker));
        stubOpenBatchBasics(account.brokerRef());
        BatchContext ctx = dcaContext(account);

        service.placeOpen(List.of(ctx), OPEN_TRADE_DATE);

        InOrder inOrder = inOrder(tradingUserProfilePort, brokerOrderPort);
        inOrder.verify(tradingUserProfilePort).findAllActive();
        inOrder.verify(brokerOrderPort).place(any(), eq(account.brokerRef()));
    }

    @Test
    void executeBatch_ledgerInsufficient_skipsOrderPlanAndNotifies() throws InterruptedException {
        // 마감 스케쥴러 plan 단계 — 전략 원장 부족 시 PLANNED 저장 건너뜀
        BigDecimal prevClose = new BigDecimal("19.00");
        Order bigBuy = anOrder()
                .id(null)
                .accountId(null)
                .strategyCycleId(null)
                .tradeDate(LocalDate.now(FIXED))
                .quantity(BigDecimal.valueOf(100))
                .price(new BigDecimal("500.00"))
                .build().withLeg("TEST_BIG_BUY");

        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, new BigDecimal("500.00"), prevClose);
        givenLedger(STRATEGY, NORMAL_HISTORY);
        givenInfinitePlan(bigBuy);
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any()))
                .thenReturn(List.of());
        when(cyclePositionStore.findLatestOne(STRATEGY_CYCLE.id())).thenReturn(Optional.of(NORMAL_HISTORY)); // 원장 deposit=1000
        // 원장 부족: BUY $50,000 > 전략 원장 $1,000

        service.placeClose(List.of(CONTEXT), TODAY);

        // 알림 발송
        verify(eventPublisher).publishEvent(new InsufficientBalanceEvent(USER.userId(), ACCOUNT.id(), ACCOUNT.nickname(), StrategyTicker.SOXL, StrategyType.INFINITE, 0, false, OrderDirection.BUY));
        // 저장 없음
        verify(orderStore, never()).saveAll(any());
        verify(cyclePositionStore, never()).save(any());
        // 증권사 접수 없음 — 접수 단계는 거치지만(INFINITE는 주문 0건이어도 리포트 대상) 낼 주문이 없다
        verify(brokerOrderPort, never()).place(any(), any());
    }

    @Test
    void executeBatch_originalBuyFitsButPreparedBuyExceedsBudget_rejectsBuyAndSavesSell()
            throws InterruptedException {
        Order originalBuy = template().price(new BigDecimal("30.00")).build().withLeg("TEST_ORIGINAL_BUY");
        Order sell = template().direction(OrderDirection.SELL).price(new BigDecimal("35.00")).build().withLeg("TEST_CLOSE_SELL");
        Order cappedBuy = anOrder()
                .id(null)
                .accountId(null)
                .strategyCycleId(null)
                .tradeDate(LocalDate.now(FIXED))
                .quantity(BigDecimal.valueOf(2))
                .price(new BigDecimal("23.10"))
                .build().withLeg("TEST_CAPPED_BUY");
        Order correction = template().price(new BigDecimal("10.00")).build().withLeg("TEST_CORRECTION_BUY");

        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, PRICE, new BigDecimal("19.00"));
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        givenLedger(STRATEGY, NORMAL_HISTORY);
        when(infiniteStrategy.buildOrders(any(InfinitePosition.class), any(LocalDate.class)))
                .thenReturn(List.of(originalBuy.toPlanned(), sell.toPlanned()));
        when(infiniteStrategy.buildCappedBuyOrders(any(InfinitePosition.class), any(LocalDate.class),
                eq(List.of(originalBuy.toPlanned())), eq(new BigDecimal("23.10"))))
                .thenReturn(List.of(cappedBuy.toPlanned(), correction.toPlanned()));
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any()))
                .thenReturn(List.of());
        // 원본 BUY $30은 통과하지만 준비된 BUY $56.20(23.10×2+10.00)은 전략 원장 $50을 초과한다.
        when(cyclePositionStore.findLatestOne(STRATEGY_CYCLE.id())).thenReturn(Optional.of(positionOf(STRATEGY_CYCLE, "50.00", new BigDecimal("20.00"))));
        givenNoExecutions();

        service.placeClose(List.of(CONTEXT), TODAY);

        verify(orderStore).saveAll(argThat(saved -> saved.size() == 1
                && saved.getFirst().direction() == OrderDirection.SELL));
        verify(eventPublisher).publishEvent(
                new InsufficientBalanceEvent(USER.userId(), ACCOUNT.id(), ACCOUNT.nickname(), StrategyTicker.SOXL, StrategyType.INFINITE, 0, false, OrderDirection.BUY));
    }

    @Test
    void executeBatch_saveFailure_doesNotStopOtherAccount() throws InterruptedException {
        TradingAccount failingAccount = account("00000000-0000-0000-0000-000000000001");
        TradingAccount succeedingAccount = account("00000000-0000-0000-0000-000000000002");
        Strategy failingStrategy = strategy(failingAccount);
        Strategy succeedingStrategy = strategy(succeedingAccount);
        StrategyCycle failingCycle = cycleOf(failingStrategy, "1000.00");
        StrategyCycle succeedingCycle = cycleOf(succeedingStrategy, "1000.00");
        TradingUserProfile failingUser = TradingFixtures.tradingUserProfile(failingAccount.userId());
        TradingUserProfile succeedingUser = TradingFixtures.tradingUserProfile(succeedingAccount.userId());
        Order buy = buyTemplate(StrategyTicker.SOXL, "20.00", OrderTiming.AT_CLOSE);
        Order succeedingPlanned = plannedBuy(succeedingAccount, succeedingCycle, "20.00");
        RuntimeException saveFailure = new RuntimeException("account A save failure");

        givenMarketOpen();
        stubStartSnapshots(failingAccount.brokerRef(), Map.of(StrategyTicker.SOXL, new PriceSnapshot(new BigDecimal("500.00"), new BigDecimal("19.00"))));
        stubStartSnapshots(succeedingAccount.brokerRef(), Map.of(StrategyTicker.SOXL, new PriceSnapshot(new BigDecimal("500.00"), new BigDecimal("19.00")))); // 현재가는 계좌별 조회
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        givenLedger(failingStrategy, NORMAL_HISTORY);
        givenLedger(succeedingStrategy, NORMAL_HISTORY);
        givenInfinitePlan(buy);
        when(orderStore.findPlannedOrPlacedByCycleAndDate(any(), any())).thenReturn(List.of());
        doAnswer(invocation -> {
            List<Order> saved = invocation.getArgument(0);
            if (saved.getFirst().accountId().equals(failingAccount.id())) throw saveFailure;
            return null;
        }).when(orderStore).saveAll(anyList());
        when(orderStore.findPlannedByCycleAndDate(eq(succeedingCycle.id()), any())).thenReturn(List.of(succeedingPlanned));
        when(brokerOrderPort.place(eq(instructionOf(succeedingPlanned)), eq(succeedingAccount.brokerRef())))
                .thenReturn(brokerResult("ORD-B-SUCCESS"));
        lenient().when(tossExecutionPort.getExecutions(any(), any(), any(), eq(succeedingAccount.brokerRef()))).thenReturn(List.of());

        service.placeClose(List.of(
                new BatchContext(failingStrategy, failingCycle, failingAccount, failingUser),
                new BatchContext(succeedingStrategy, succeedingCycle, succeedingAccount, succeedingUser)), TODAY);

        verify(orderStore, times(2)).saveAll(anyList());
        verify(brokerOrderPort).place(eq(instructionOf(succeedingPlanned)), eq(succeedingAccount.brokerRef()));
        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingErrorEvent tee
                && tee.message().equals(saveFailure.getMessage())));
    }

    @Test
    void executeBatch_rejectionNotificationFailure_doesNotStopOtherAccount() throws InterruptedException {
        TradingAccount failingAccount = account("00000000-0000-0000-0000-000000000001");
        TradingAccount succeedingAccount = account("00000000-0000-0000-0000-000000000002");
        Strategy failingStrategy = strategy(failingAccount);
        Strategy succeedingStrategy = strategy(succeedingAccount);
        StrategyCycle failingCycle = cycleOf(failingStrategy, "1000.00");
        StrategyCycle succeedingCycle = cycleOf(succeedingStrategy, "1000.00");
        TradingUserProfile failingUser = TradingFixtures.tradingUserProfile(failingAccount.userId());
        TradingUserProfile succeedingUser = TradingFixtures.tradingUserProfile(succeedingAccount.userId());
        Order rejectedBuy = anOrder()
                .id(null)
                .accountId(null)
                .strategyCycleId(null)
                .tradeDate(LocalDate.now(FIXED))
                .quantity(BigDecimal.valueOf(100))
                .price(new BigDecimal("500.00"))
                .build().withLeg("TEST_REJECTED_BUY");
        RuntimeException notificationFailure = new RuntimeException("account A notification failure");

        givenMarketOpen();
        stubStartSnapshots(failingAccount.brokerRef(), Map.of(StrategyTicker.SOXL, new PriceSnapshot(new BigDecimal("500.00"), new BigDecimal("19.00"))));
        // 현재가는 계좌별 조회 — 두 계좌 모두 스텁한다
        stubStartSnapshots(succeedingAccount.brokerRef(), Map.of(StrategyTicker.SOXL, new PriceSnapshot(new BigDecimal("500.00"), new BigDecimal("19.00"))));
        givenLedger(failingStrategy, NORMAL_HISTORY);
        givenLedger(succeedingStrategy, NORMAL_HISTORY);
        givenInfinitePlan(rejectedBuy);
        when(orderStore.findPlannedOrPlacedByCycleAndDate(any(), any())).thenReturn(List.of());
        doThrow(notificationFailure).when(eventPublisher).publishEvent(
                new InsufficientBalanceEvent(failingUser.userId(), failingAccount.id(), failingAccount.nickname(), StrategyTicker.SOXL, StrategyType.INFINITE, 0, false, OrderDirection.BUY));
        doThrow(new RuntimeException("secondary user notify failure"))
                .when(eventPublisher).publishEvent(any(TradingProblemEvent.class));

        service.placeClose(List.of(
                new BatchContext(failingStrategy, failingCycle, failingAccount, failingUser),
                new BatchContext(succeedingStrategy, succeedingCycle, succeedingAccount, succeedingUser)), TODAY);

        verify(eventPublisher).publishEvent(
                new InsufficientBalanceEvent(succeedingUser.userId(), succeedingAccount.id(), succeedingAccount.nickname(), StrategyTicker.SOXL, StrategyType.INFINITE, 0, false, OrderDirection.BUY));
        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingErrorEvent tee
                && tee.message().equals(notificationFailure.getMessage())));
    }

    @Test
    void executeBatch_privacyBuyRejected_stillSavesApprovedSell() throws InterruptedException {
        Strategy privacy = aStrategy().accountId(ACCOUNT.id()).type(StrategyType.PRIVACY).build();
        StrategyCycle privacyCycle = cycleOf(privacy, "10.00");
        CyclePosition history = positionOf(privacyCycle, "10.00", new BigDecimal("20.00"));
        PrivacyTradeBase privacyBase = new PrivacyTradeBase(
                UUID.randomUUID(), new BigDecimal("20.00"), 10, BigDecimal.ZERO, new BigDecimal("20.00"), List.of());
        Order buy = anOrder()
                .id(null)
                .accountId(null)
                .strategyCycleId(null)
                .tradeDate(LocalDate.now(FIXED))
                .quantity(BigDecimal.valueOf(100))
                .price(new BigDecimal("500.00"))
                .build().withLeg("TEST_PRIVACY_BUY");
        Order sell = template().direction(OrderDirection.SELL).price(new BigDecimal("25.00")).build().withLeg("TEST_PRIVACY_SELL");

        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, PRICE, new BigDecimal("19.00"));
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        givenLedger(privacy, history);
        when(cyclePositionStore.findLatestOne(privacyCycle.id())).thenReturn(Optional.of(history)); // 저장 직전 매도 수량 판정이 읽는 원장
        when(privacyTradePort.findTodayTrade(any())).thenReturn(Optional.of(privacyBase));
        when(privacyStrategy.buildOrders(any(), any(), any())).thenReturn(List.of(buy.toPlanned(), sell.toPlanned()));
        givenNoExecutions();

        service.placeClose(List.of(new BatchContext(privacy, privacyCycle, ACCOUNT, USER)), TODAY);

        verify(orderStore).saveAll(argThat(saved -> saved.size() == 1
                && saved.getFirst().direction() == OrderDirection.SELL
                && saved.getFirst().timing() == OrderTiming.AT_CLOSE));
        verify(eventPublisher).publishEvent(
                new InsufficientBalanceEvent(USER.userId(), ACCOUNT.id(), ACCOUNT.nickname(), StrategyTicker.SOXL, StrategyType.PRIVACY, 0, false, OrderDirection.BUY));
    }

    @Test
    void executeBatch_existingAtOpenSell_doesNotBlockMissingAtCloseBuy() throws InterruptedException {
        Order existingSell = savedOrder(STRATEGY_CYCLE).timing(OrderTiming.AT_OPEN).direction(OrderDirection.SELL)
                .price(new BigDecimal("25.00")).status(OrderStatus.PLACED).externalOrderId("ORD-SELL-OPEN").build();
        Order buyTemplate = buyTemplate(StrategyTicker.SOXL, "20.00", OrderTiming.AT_CLOSE);
        Order buyPlanned = savedOrder(STRATEGY_CYCLE).orderType(OrderType.LIMIT).price(new BigDecimal("20.00")).build();

        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, PRICE, new BigDecimal("19.00"));
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        givenLedger(STRATEGY, NORMAL_HISTORY);
        givenInfinitePlan(buyTemplate);
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any()))
                .thenReturn(List.of(existingSell));
        when(orderStore.findPlannedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any())).thenReturn(List.of(buyPlanned));
        lenient().when(orderStore.findPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any())).thenReturn(List.of(existingSell));
        when(brokerOrderPort.place(eq(instructionOf(buyPlanned)), eq(ACCOUNT_REF))).thenReturn(brokerResult("ORD-BUY-CLOSE"));
        givenNoExecutions();

        service.placeClose(List.of(CONTEXT), TODAY);

        verify(orderStore).saveAll(argThat(saved -> saved.size() == 1
                && saved.getFirst().timing() == OrderTiming.AT_CLOSE
                && saved.getFirst().direction() == OrderDirection.BUY));
        verify(brokerOrderPort).place(eq(instructionOf(buyPlanned)), eq(ACCOUNT_REF));
    }

    @Test
    void executeBatch_existingConcreteBuyLeg_savesOnlyMissingBuyLegs() throws InterruptedException {
        Order existing = savedOrder(STRATEGY_CYCLE).orderLeg("INFINITE_EARLY_AVG_BUY").price(new BigDecimal("20.00")).build();
        Order avg = buyTemplate(StrategyTicker.SOXL, "20.00", OrderTiming.AT_CLOSE).withLeg("INFINITE_EARLY_AVG_BUY");
        Order ref = buyTemplate(StrategyTicker.SOXL, "22.00", OrderTiming.AT_CLOSE).withLeg("INFINITE_EARLY_REF_BUY");
        Order correction = buyTemplate(StrategyTicker.SOXL, "18.00", OrderTiming.AT_CLOSE).withLeg("INFINITE_CORRECTION_01");

        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        givenLedger(STRATEGY, NORMAL_HISTORY);
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any()))
                .thenReturn(List.of(existing));
        when(infiniteStrategy.buildOrders(any(InfinitePosition.class), any(LocalDate.class)))
                .thenReturn(List.of(avg.toPlanned(), ref.toPlanned(), correction.toPlanned()));
        when(orderStore.findPlannedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any())).thenReturn(List.of(existing));

        service.placeClose(List.of(CONTEXT), TODAY);

        verify(orderStore).saveAll(argThat(saved -> saved.size() == 2
                && saved.stream().map(Order::orderLeg).toList()
                .containsAll(List.of("INFINITE_EARLY_REF_BUY", "INFINITE_CORRECTION_01"))));
    }

    private Order infiniteOrder(OrderDirection direction, String leg, String price) {
        return anOrder().accountId(ACCOUNT.id()).strategyCycleId(STRATEGY_CYCLE.id()).tradeDate(TODAY)
                .direction(direction).orderLeg(leg).quantity(BigDecimal.ONE).price(new BigDecimal(price)).build();
    }

    // 같은 날 재실행 — 기존 주문 existing을 두고 전략이 planned를 다시 계산하는 상황
    private void rerunClose(List<Order> existing, List<Order> planned) throws InterruptedException {
        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        givenLedger(STRATEGY, NORMAL_HISTORY);
        lenient().when(cyclePositionStore.findLatestOne(STRATEGY_CYCLE.id())).thenReturn(Optional.of(NORMAL_HISTORY));
        when(infiniteStrategy.buildOrders(any(InfinitePosition.class), any(LocalDate.class)))
                .thenReturn(planned.stream().map(Order::toPlanned).toList());
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any())).thenReturn(existing);
        when(orderStore.findPlannedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any())).thenReturn(existing);
        lenient().when(brokerOrderPort.place(any(), eq(ACCOUNT_REF))).thenReturn(brokerResult("ORD-001"));

        service.placeClose(List.of(CONTEXT), TODAY);
    }

    @Test
    void executeBatch_rerunWithSameLegs_savesNothingAndPlacesExisting() throws InterruptedException {
        List<Order> orders = List.of(infiniteOrder(OrderDirection.BUY, "INFINITE_EARLY_AVG_BUY", "20.00"),
                infiniteOrder(OrderDirection.BUY, "INFINITE_EARLY_REF_BUY", "22.00"),
                infiniteOrder(OrderDirection.BUY, "INFINITE_CORRECTION_01", "19.00"));

        rerunClose(orders, orders);

        verify(orderStore, never()).saveAll(any());
        verify(brokerOrderPort, times(3)).place(any(), eq(ACCOUNT_REF));
    }

    // 사용자가 취소한 leg는 매수·매도 모두 재실행이 다시 만든다
    @Test
    void executeBatch_rerunAfterCancel_recreatesMissingSellLeg() throws InterruptedException {
        Order buy = infiniteOrder(OrderDirection.BUY, "INFINITE_LATE_REF_BUY", "20.00");
        Order sell = infiniteOrder(OrderDirection.SELL, "INFINITE_LOC_SELL", "21.00");

        rerunClose(List.of(buy), List.of(buy, sell));

        verify(orderStore).saveAll(argThat(saved -> saved.size() == 1 && saved.getFirst().orderLeg().equals("INFINITE_LOC_SELL")));
    }

    // 재실행 사이 현재가가 올라 캡 병합이 풀려도 1회분을 다시 사지 않는다
    @Test
    void executeBatch_rerunWithDifferentShape_doesNotBuyTwice() throws InterruptedException {
        Order merged = infiniteOrder(OrderDirection.BUY, "INFINITE_EARLY_MERGED_BUY", "20.00");

        rerunClose(List.of(merged), List.of(infiniteOrder(OrderDirection.BUY, "INFINITE_EARLY_AVG_BUY", "20.00"),
                infiniteOrder(OrderDirection.BUY, "INFINITE_EARLY_REF_BUY", "22.00")));

        verify(orderStore, never()).saveAll(any());
        verify(brokerOrderPort, times(1)).place(any(), eq(ACCOUNT_REF));
    }

    // 저장된 BUY가 접수 직전 캡(현재가×1.05)을 넘으면 재실행에서도 재캡한다 — 예전엔 재계산을 건너뛰어 빠졌다
    @Test
    void executeBatch_rerun_stillRecapsBeforePlacement() throws InterruptedException {
        Order buy = infiniteOrder(OrderDirection.BUY, "INFINITE_LATE_REF_BUY", "99.00");

        rerunClose(List.of(buy), List.of(buy));

        verify(infiniteStrategy, atLeastOnce()).buildCappedBuyOrders(any(), any(), any(), any());
        verify(strategyCycleStore, atLeastOnce()).lockForUpdate(STRATEGY_CYCLE.id());
    }

    @Test
    void executeBatch_existingInfiniteBaseWithoutCorrections_doesNotSkipOrderComputer() throws InterruptedException {
        Order avg = savedOrder(STRATEGY_CYCLE).orderLeg("INFINITE_EARLY_AVG_BUY").price(new BigDecimal("20.00")).build();
        Order ref = savedOrder(STRATEGY_CYCLE).orderLeg("INFINITE_EARLY_REF_BUY").price(new BigDecimal("22.00")).build();
        Order correction = buyTemplate(StrategyTicker.SOXL, "18.00", OrderTiming.AT_CLOSE)
                .withLeg("INFINITE_CORRECTION_01");

        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        givenLedger(STRATEGY, NORMAL_HISTORY);
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any()))
                .thenReturn(List.of(avg, ref));
        givenInfinitePlan(correction);
        when(orderStore.findPlannedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any())).thenReturn(List.of(avg, ref));

        service.placeClose(List.of(CONTEXT), TODAY);

        verify(infiniteStrategy).buildOrders(any(InfinitePosition.class), any(LocalDate.class));
        verify(orderStore).saveAll(argThat(saved -> saved.size() == 1
                && saved.getFirst().orderLeg().equals("INFINITE_CORRECTION_01")));
    }

    @Test
    void placeOpen_existingCompleteAtCloseBuyLegs_doesNotSkipMissingAtOpenSell() throws InterruptedException {
        Order avg = savedOrder(STRATEGY_CYCLE).orderLeg("INFINITE_EARLY_AVG_BUY").price(new BigDecimal("20.00")).build();
        Order ref = savedOrder(STRATEGY_CYCLE).orderLeg("INFINITE_EARLY_REF_BUY").price(new BigDecimal("22.00")).build();
        Order correction1 = avg.withLeg("INFINITE_CORRECTION_01");
        Order correction2 = avg.withLeg("INFINITE_CORRECTION_02");
        Order correction3 = avg.withLeg("INFINITE_CORRECTION_03");
        Order sellTemplate = template().orderType(OrderType.LIMIT).timing(OrderTiming.AT_OPEN).direction(OrderDirection.SELL)
                .price(new BigDecimal("25.00")).build().withLeg("INFINITE_LIMIT_SELL");
        Order sellPlanned = savedOrder(STRATEGY_CYCLE).orderType(OrderType.LIMIT).timing(OrderTiming.AT_OPEN).direction(OrderDirection.SELL)
                .orderLeg("INFINITE_LIMIT_SELL").price(new BigDecimal("25.00")).build();

        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        givenLedger(STRATEGY, NORMAL_HISTORY);
        when(cyclePositionStore.findLatestOne(STRATEGY_CYCLE.id())).thenReturn(Optional.of(NORMAL_HISTORY)); // 저장 직전 매도 수량 판정이 읽는 원장
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any()))
                .thenReturn(List.of(avg, ref, correction1, correction2, correction3));
        givenInfinitePlan(sellTemplate);
        when(orderStore.findAtOpenPlannedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any()))
                .thenReturn(List.of(sellPlanned));
        when(brokerOrderPort.place(eq(instructionOf(sellPlanned)), eq(ACCOUNT_REF)))
                .thenReturn(brokerResult("ORD-OPEN-SELL"));

        service.placeOpen(List.of(CONTEXT), OPEN_TRADE_DATE);

        verify(infiniteStrategy).buildOrders(any(InfinitePosition.class), any(LocalDate.class));
        verify(orderStore).saveAll(argThat(saved -> saved.size() == 1
                && saved.getFirst().orderLeg().equals("INFINITE_LIMIT_SELL")));
        verify(brokerOrderPort).place(eq(instructionOf(sellPlanned)), eq(ACCOUNT_REF));
    }

    @Test
    void executeBatch_unknownNewTemplateLeg_isRejectedBeforeSave() throws InterruptedException {
        Order unknown = template().price(new BigDecimal("20.00")).build();

        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        givenLedger(STRATEGY, NORMAL_HISTORY);
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any()))
                .thenReturn(List.of());
        givenInfinitePlan(unknown);

        service.placeClose(List.of(CONTEXT), TODAY);

        verify(orderStore, never()).saveAll(anyList());
        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingErrorEvent tee
                && tee.message().contains("주문 구간이 누락된 주문이")));
    }

    @Test
    void executeBatch_existingPartialInfiniteConcreteLegs_doesNotSkipOrderComputer() throws InterruptedException {
        Order avg = savedOrder(STRATEGY_CYCLE).orderLeg("INFINITE_EARLY_AVG_BUY").price(new BigDecimal("20.00")).build();
        Order ref = buyTemplate(StrategyTicker.SOXL, "22.00", OrderTiming.AT_CLOSE)
                .withLeg("INFINITE_EARLY_REF_BUY");

        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        givenLedger(STRATEGY, NORMAL_HISTORY);
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any())).thenReturn(List.of(avg));
        givenInfinitePlan(ref);
        when(orderStore.findPlannedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any())).thenReturn(List.of(avg));

        service.placeClose(List.of(CONTEXT), TODAY);

        verify(infiniteStrategy).buildOrders(any(InfinitePosition.class), any(LocalDate.class));
    }

    @Test
    void executeBatch_existingReverseSellOnly_computesAndSavesReverseBuy() throws InterruptedException {
        Order existingSell = savedOrder(STRATEGY_CYCLE).direction(OrderDirection.SELL).price(new BigDecimal("25.00")).build()
                .withLeg("REVERSE_INFINITE_LOC_SELL");
        Order reverseBuy = Order.fromPlanned(PlannedOrder.of(LocalDate.now(FIXED), StrategyTicker.SOXL, OrderType.LOC,
                OrderDirection.BUY, 1, new BigDecimal("21.99"), "REVERSE_INFINITE_LOC_BUY"), null, null);
        CyclePositionInfiniteDetail latestReverse = new CyclePositionInfiniteDetail(UUID.randomUUID(), true);
        CyclePositionInfiniteDetail previousReverse = new CyclePositionInfiniteDetail(UUID.randomUUID(), true);

        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        givenLedger(STRATEGY, NORMAL_HISTORY);
        lenient().when(cyclePositionStore.findLatestByCycleId(STRATEGY_CYCLE.id(), 5)).thenReturn(List.of(NORMAL_HISTORY));
        when(cyclePositionStore.findLatestInfiniteDetails(STRATEGY_CYCLE.id(), 2))
                .thenReturn(List.of(latestReverse, previousReverse));
        when(reverseStrategy.buildOrders(any(ReverseModePosition.class), any(LocalDate.class)))
                .thenReturn(List.of(reverseBuy.toPlanned()));
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any()))
                .thenReturn(List.of(existingSell));
        when(orderStore.findPlannedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any())).thenReturn(List.of(existingSell));
        when(brokerOrderPort.place(eq(instructionOf(existingSell)), eq(ACCOUNT_REF)))
                .thenReturn(brokerResult("ORD-SELL-001"));
        givenNoExecutions();

        service.placeClose(List.of(CONTEXT), TODAY);

        verify(reverseStrategy).buildOrders(any(ReverseModePosition.class), any(LocalDate.class));
        verify(orderStore).saveAll(argThat(saved -> saved.size() == 1
                && saved.getFirst().timing() == OrderTiming.AT_CLOSE
                && saved.getFirst().direction() == OrderDirection.BUY
                && saved.getFirst().orderLeg().equals("REVERSE_INFINITE_LOC_BUY")));
    }

    @Test
    void executeBatch_existingReverseBuyOnly_computesAndSavesReverseSell() throws InterruptedException {
        Order existingBuy = savedOrder(STRATEGY_CYCLE).orderLeg("REVERSE_INFINITE_LOC_BUY").price(new BigDecimal("21.99")).build();
        Order reverseSell = Order.fromPlanned(PlannedOrder.of(LocalDate.now(FIXED), StrategyTicker.SOXL, OrderType.LOC,
                OrderDirection.SELL, 1, new BigDecimal("22.00"), "REVERSE_INFINITE_LOC_SELL"), null, null);
        CyclePositionInfiniteDetail latestReverse = new CyclePositionInfiniteDetail(UUID.randomUUID(), true);
        CyclePositionInfiniteDetail previousReverse = new CyclePositionInfiniteDetail(UUID.randomUUID(), true);

        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        givenLedger(STRATEGY, NORMAL_HISTORY);
        when(cyclePositionStore.findLatestOne(STRATEGY_CYCLE.id())).thenReturn(Optional.of(NORMAL_HISTORY)); // 저장 직전 매도 수량 판정이 읽는 원장
        lenient().when(cyclePositionStore.findLatestByCycleId(STRATEGY_CYCLE.id(), 5)).thenReturn(List.of(NORMAL_HISTORY));
        when(cyclePositionStore.findLatestInfiniteDetails(STRATEGY_CYCLE.id(), 2))
                .thenReturn(List.of(latestReverse, previousReverse));
        when(reverseStrategy.buildOrders(any(ReverseModePosition.class), any(LocalDate.class)))
                .thenReturn(List.of(reverseSell.toPlanned()));
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any()))
                .thenReturn(List.of(existingBuy));
        when(orderStore.findPlannedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any())).thenReturn(List.of(existingBuy));
        when(brokerOrderPort.place(eq(instructionOf(existingBuy)), eq(ACCOUNT_REF)))
                .thenReturn(brokerResult("ORD-BUY-001"));
        givenNoExecutions();

        service.placeClose(List.of(CONTEXT), TODAY);

        verify(reverseStrategy).buildOrders(any(ReverseModePosition.class), any(LocalDate.class));
        verify(orderStore).saveAll(argThat(saved -> saved.size() == 1
                && saved.getFirst().timing() == OrderTiming.AT_CLOSE
                && saved.getFirst().direction() == OrderDirection.SELL
                && saved.getFirst().orderLeg().equals("REVERSE_INFINITE_LOC_SELL")));
    }

    @Test
    void executeBatch_existingReverseSellLegWithBuyDirection_computesAndSavesReverseSell() throws InterruptedException {
        Order existingBuy = savedOrder(STRATEGY_CYCLE).orderLeg("REVERSE_INFINITE_LOC_BUY").price(new BigDecimal("21.99")).build();
        Order wrongDirectionSellLeg = savedOrder(STRATEGY_CYCLE).orderLeg("REVERSE_INFINITE_LOC_SELL").price(new BigDecimal("22.00")).build();
        Order reverseSell = Order.fromPlanned(PlannedOrder.of(LocalDate.now(FIXED), StrategyTicker.SOXL, OrderType.LOC,
                OrderDirection.SELL, 1, new BigDecimal("22.00"), "REVERSE_INFINITE_LOC_SELL"), null, null);
        CyclePositionInfiniteDetail latestReverse = new CyclePositionInfiniteDetail(UUID.randomUUID(), true);
        CyclePositionInfiniteDetail previousReverse = new CyclePositionInfiniteDetail(UUID.randomUUID(), true);

        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        givenLedger(STRATEGY, NORMAL_HISTORY);
        when(cyclePositionStore.findLatestOne(STRATEGY_CYCLE.id())).thenReturn(Optional.of(NORMAL_HISTORY)); // 저장 직전 매도 수량 판정이 읽는 원장
        lenient().when(cyclePositionStore.findLatestByCycleId(STRATEGY_CYCLE.id(), 5)).thenReturn(List.of(NORMAL_HISTORY));
        when(cyclePositionStore.findLatestInfiniteDetails(STRATEGY_CYCLE.id(), 2))
                .thenReturn(List.of(latestReverse, previousReverse));
        when(reverseStrategy.buildOrders(any(ReverseModePosition.class), any(LocalDate.class)))
                .thenReturn(List.of(reverseSell.toPlanned()));
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any()))
                .thenReturn(List.of(existingBuy, wrongDirectionSellLeg));
        when(orderStore.findPlannedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any()))
                .thenReturn(List.of(existingBuy, wrongDirectionSellLeg));
        when(brokerOrderPort.place(eq(instructionOf(existingBuy)), eq(ACCOUNT_REF)))
                .thenReturn(brokerResult("ORD-BUY-001"));
        when(brokerOrderPort.place(eq(instructionOf(wrongDirectionSellLeg)), eq(ACCOUNT_REF)))
                .thenReturn(brokerResult("ORD-WRONG-001"));
        givenNoExecutions();

        service.placeClose(List.of(CONTEXT), TODAY);

        verify(reverseStrategy).buildOrders(any(ReverseModePosition.class), any(LocalDate.class));
        verify(orderStore).saveAll(argThat(saved -> saved.size() == 1
                && saved.getFirst().timing() == OrderTiming.AT_CLOSE
                && saved.getFirst().direction() == OrderDirection.SELL
                && saved.getFirst().orderLeg().equals("REVERSE_INFINITE_LOC_SELL")));
    }

    @Test
    void executeBatch_computeEmptyWithExistingOrders_preservesPlacement() throws InterruptedException {
        Strategy privacy = aStrategy().accountId(ACCOUNT.id()).type(StrategyType.PRIVACY).build();
        StrategyCycle privacyCycle = cycleOf(privacy, "1000.00");
        CyclePosition history = positionOf(privacyCycle, "1000.00", new BigDecimal("20.00"));
        Order existingSell = savedOrder(privacyCycle).direction(OrderDirection.SELL).price(new BigDecimal("25.00")).build();

        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, PRICE, new BigDecimal("19.00"));
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        givenLedger(privacy, history);
        when(privacyTradePort.findTodayTrade(any())).thenReturn(Optional.empty());
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(privacyCycle.id()), any()))
                .thenReturn(List.of(existingSell));
        when(orderStore.findPlannedByCycleAndDate(eq(privacyCycle.id()), any())).thenReturn(List.of(existingSell));
        when(brokerOrderPort.place(eq(instructionOf(existingSell)), eq(ACCOUNT_REF)))
                .thenReturn(brokerResult("ORD-PRIVACY-SELL"));
        givenNoExecutions();

        service.placeClose(List.of(new BatchContext(privacy, privacyCycle, ACCOUNT, USER)), TODAY);

        verify(orderStore, never()).saveAll(anyList());
        verify(brokerOrderPort).place(eq(instructionOf(existingSell)), eq(ACCOUNT_REF));
        verify(privacyStrategy, never()).buildOrders(any(), any(), any());
    }

    // 마감 배치 장전 가드 — MISSING_SELL 기준표면 신규 PRIVACY 주문은 만들지 않되, 이미 있는 주문은 접수·체결 조회까지 이어간다
    @Test
    void executeBatch_privacyBaseWithIssues_skipsNewPrivacyOrdersButKeepsExistingOrders() throws InterruptedException {
        Strategy privacy = aStrategy().accountId(ACCOUNT.id()).type(StrategyType.PRIVACY).build();
        StrategyCycle privacyCycle = cycleOf(privacy, "1000.00");
        CyclePosition history = positionOf(privacyCycle, "1000.00", new BigDecimal("20.00"));
        Order existingSell = savedOrder(privacyCycle).direction(OrderDirection.SELL).price(new BigDecimal("25.00")).build();
        PrivacyTradeBase missingSellBase = new PrivacyTradeBase(
                UUID.randomUUID(), new BigDecimal("20.00"), 10, BigDecimal.ZERO, new BigDecimal("20.00"), List.of());

        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, PRICE, new BigDecimal("19.00"));
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        givenLedger(privacy, history);
        when(privacyTradePort.findTodayTrade(any())).thenReturn(Optional.of(missingSellBase));
        when(privacyValidation.inspect(missingSellBase)).thenReturn(missingSellReport());
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(privacyCycle.id()), any()))
                .thenReturn(List.of(existingSell));
        when(orderStore.findPlannedByCycleAndDate(eq(privacyCycle.id()), any())).thenReturn(List.of(existingSell));
        when(brokerOrderPort.place(eq(instructionOf(existingSell)), eq(ACCOUNT_REF)))
                .thenReturn(brokerResult("ORD-PRIVACY-SELL"));
        givenNoExecutions();

        placeAndReportSubmitted(List.of(new BatchContext(privacy, privacyCycle, ACCOUNT, USER)), TODAY);

        verify(privacyStrategy, never()).buildOrders(any(), any(), any()); // 신규 계획 없음
        verify(orderStore, never()).saveAll(anyList());
        verify(brokerOrderPort).place(eq(instructionOf(existingSell)), eq(ACCOUNT_REF)); // 기존 주문은 접수
        verify(tossExecutionPort).getExecutions(any(), any(), any(), eq(ACCOUNT_REF));    // 체결 조회·리포트까지 진행
        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingErrorEvent t && t.message().contains("마감 배치") && t.message().contains("MISSING_SELL")));
    }

    @Test
    void executeBatch_privacyBaseWithIssues_noExistingOrders_placesNothing() throws InterruptedException {
        Strategy privacy = aStrategy().accountId(ACCOUNT.id()).type(StrategyType.PRIVACY).build();
        StrategyCycle privacyCycle = cycleOf(privacy, "1000.00");
        CyclePosition history = positionOf(privacyCycle, "1000.00", new BigDecimal("20.00"));
        PrivacyTradeBase missingSellBase = new PrivacyTradeBase(
                UUID.randomUUID(), new BigDecimal("20.00"), 10, BigDecimal.ZERO, new BigDecimal("20.00"), List.of());

        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, PRICE, new BigDecimal("19.00"));
        givenLedger(privacy, history);
        when(privacyTradePort.findTodayTrade(any())).thenReturn(Optional.of(missingSellBase));
        when(privacyValidation.inspect(missingSellBase)).thenReturn(missingSellReport());
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(privacyCycle.id()), any())).thenReturn(List.of());

        service.placeClose(List.of(new BatchContext(privacy, privacyCycle, ACCOUNT, USER)), TODAY);

        verify(privacyStrategy, never()).buildOrders(any(), any(), any());
        verify(orderStore, never()).saveAll(anyList());
        verify(brokerOrderPort, never()).place(any(), any());
        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingErrorEvent t && t.message().contains("장전 가드 발동")));
        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingProblemEvent t && USER.userId().equals(t.userId()) && t.message().contains("기준 매매표")));
    }

    // 기준표가 아예 없는 날 — 관리자 1건, PRIVACY 사용자 1건. 개장 배치는 PRIVACY 주문이 원래 없어 사용자에게 알리지 않는다
    @Test
    void privacyBaseMissing_alertsAdminInBothBatchesAndUserOnlyAtClose() throws InterruptedException {
        Strategy privacy = aStrategy().accountId(ACCOUNT.id()).type(StrategyType.PRIVACY).build();
        StrategyCycle privacyCycle = aStrategyCycle()
                .strategyId(privacy.id())
                .strategyVersionId(UUID.randomUUID())
                .startAmount(new BigDecimal("1000.00"))
                .startDate(LocalDate.now(FIXED).minusDays(1))
                .build();
        CyclePosition history = aCyclePosition()
                .id(null)
                .strategyCycleId(privacyCycle.id())
                .deposit(new BigDecimal("1000.00"))
                .closingPrice(PRICE)
                .avgPrice(new BigDecimal("20.00"))
                .holdings(BigDecimal.valueOf(10))
                .build();
        when(marketCalendarPort.isMarketOpen(any())).thenReturn(true);
        stubStartSnapshots(ACCOUNT_REF, Map.of(StrategyTicker.SOXL, new PriceSnapshot(PRICE, new BigDecimal("19.00"))));
        when(cyclePositionStore.findLatestOneByStrategyId(privacy.id())).thenReturn(Optional.of(history));
        when(privacyTradePort.findTodayTrade(any())).thenReturn(Optional.empty());
        lenient().when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(privacyCycle.id()), any())).thenReturn(List.of());
        List<BatchContext> contexts = List.of(new BatchContext(privacy, privacyCycle, ACCOUNT, USER));

        service.placeOpen(contexts, OPEN_TRADE_DATE);

        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingErrorEvent t && t.message().contains("기준 매매표 없음")));
        verify(eventPublisher, never()).publishEvent(argThat((Object ev) -> ev instanceof TradingProblemEvent));

        service.placeClose(contexts, TODAY);

        verify(eventPublisher, times(2)).publishEvent(argThat((Object ev) -> ev instanceof TradingErrorEvent t && t.message().contains("기준 매매표 없음")));
        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingProblemEvent t && USER.userId().equals(t.userId())
                && t.message().contains(ACCOUNT.nickname()) && t.message().contains("기준 매매표")));
        verify(orderStore, never()).saveAll(anyList());
    }

    // 개장 배치 장전 가드 — MISSING_SELL 기준표면 신규 PRIVACY 주문을 만들지 않고 "개장 배치" 알림
    @Test
    void placeOpen_privacyBaseWithIssues_noExistingOrders_placesNothing() throws InterruptedException {
        Strategy privacy = aStrategy().accountId(ACCOUNT.id()).type(StrategyType.PRIVACY).build();
        StrategyCycle privacyCycle = cycleOf(privacy, "1000.00");
        CyclePosition history = positionOf(privacyCycle, "1000.00", new BigDecimal("20.00"));
        PrivacyTradeBase missingSellBase = new PrivacyTradeBase(
                UUID.randomUUID(), new BigDecimal("20.00"), 10, BigDecimal.ZERO, new BigDecimal("20.00"), List.of());

        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, PRICE, new BigDecimal("19.00"));
        givenLedger(privacy, history);
        when(privacyTradePort.findTodayTrade(any())).thenReturn(Optional.of(missingSellBase));
        when(privacyValidation.inspect(missingSellBase)).thenReturn(missingSellReport());
        lenient().when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(privacyCycle.id()), any())).thenReturn(List.of());

        service.placeOpen(List.of(new BatchContext(privacy, privacyCycle, ACCOUNT, USER)), OPEN_TRADE_DATE);

        verify(privacyStrategy, never()).buildOrders(any(), any(), any());
        verify(orderStore, never()).saveAll(anyList());
        verify(brokerOrderPort, never()).place(any(), any());
        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingErrorEvent t && t.message().contains("개장 배치") && t.message().contains("MISSING_SELL")));
    }

    // 전일 종가(19.00)보다 30% 넘게 싼 매도가 — 관리자에게만 알리고 개장 배치는 끝까지 간다
    @Test
    void placeOpen_privacySellFarBelowPrevClose_alertsAdminAndCompletes() throws InterruptedException {
        Strategy privacy = aStrategy().accountId(ACCOUNT.id()).type(StrategyType.PRIVACY).build();
        StrategyCycle cycle = aStrategyCycle().strategyId(privacy.id()).startDate(LocalDate.now(FIXED).minusDays(1)).build();
        PrivacyTradeBase base = new PrivacyTradeBase(UUID.randomUUID(), new BigDecimal("20.00"), 10, BigDecimal.ZERO, new BigDecimal("1000.00"),
                List.of(new PrivacyTradeBase.PrivacyTrade(OPEN_TRADE_DATE, StrategyTicker.SOXL, OrderType.LIMIT, OrderDirection.SELL, 10, new BigDecimal("2.20"))));
        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, PRICE, new BigDecimal("19.00"));
        givenLedger(privacy, NORMAL_HISTORY);
        when(privacyTradePort.findTodayTrade(any())).thenReturn(Optional.of(base));

        service.placeOpen(List.of(new BatchContext(privacy, cycle, ACCOUNT, USER)), OPEN_TRADE_DATE);

        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingErrorEvent t
                && t.message().contains("매도가 확인 필요") && t.message().contains("19.00")));
        verify(privacyStrategy).buildOrders(any(), eq(new BigDecimal("19.00")), any()); // 알림만 — 기준표는 그대로 계획에 쓴다
        verify(batchRunStore).recordPhase(TradingBatchJob.OPEN, OPEN_TRADE_DATE, TradingBatchPhase.DONE);
    }

    // 개장 계획 실패 — PRIVACY는 마감 배치가 사용자에게 알리므로 개장 때는 관리자에게만, 다른 전략은 사용자에게도 알린다
    @ParameterizedTest
    @EnumSource(value = StrategyType.class, names = {"PRIVACY", "INFINITE"})
    void placeOpen_planFailure_notifiesUserExceptPrivacy(StrategyType type) throws InterruptedException {
        Strategy strategy = aStrategy().accountId(ACCOUNT.id()).type(type).build();
        StrategyCycle cycle = aStrategyCycle().strategyId(strategy.id()).startDate(LocalDate.now(FIXED).minusDays(1)).build();
        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        when(cyclePositionStore.findLatestOneByStrategyId(strategy.id())).thenThrow(new IllegalStateException("원장 조회 실패"));

        service.placeOpen(List.of(new BatchContext(strategy, cycle, ACCOUNT, USER)), OPEN_TRADE_DATE);

        verify(eventPublisher).publishEvent(new TradingErrorEvent("원장 조회 실패"));
        verify(eventPublisher, times(type == StrategyType.PRIVACY ? 0 : 1)).publishEvent(argThat((Object ev) ->
                ev instanceof TradingProblemEvent t && USER.userId().equals(t.userId()) && t.message().contains("개장 주문 계획")));
    }

    private static com.kista.tradingcore.privacy.domain.model.PrivacyTradeValidationReport missingSellReport() {
        return new com.kista.tradingcore.privacy.domain.model.PrivacyTradeValidationReport(List.of(
                new com.kista.tradingcore.privacy.domain.model.PrivacyTradeValidationReport.Issue(
                        com.kista.tradingcore.privacy.domain.model.PrivacyTradeValidationReport.Severity.WARNING, "MISSING_SELL", "SELL 주문이 없습니다")));
    }

    @Test
    void executeBatch_skipBranch_recomputesPositionForBuyCapping() throws InterruptedException {
        // 장 개시 스케쥴러 먼저 실행 → 오늘 주문 존재 → skip 분기 → position 재계산 → BUY 접수
        Order existingSell = savedOrder(STRATEGY_CYCLE).timing(OrderTiming.AT_OPEN).direction(OrderDirection.SELL)
                .price(new BigDecimal("25.00")).status(OrderStatus.PLACED).externalOrderId("ORD-SELL-001").build();
        Order existingBuy = savedOrder(STRATEGY_CYCLE).price(PRICE).build();
        Order placedBuy = template().price(PRICE).status(OrderStatus.PLACED).externalOrderId("ORD-BUY-001").build();

        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, PRICE, new BigDecimal("19.00"));
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        givenLedger(STRATEGY, NORMAL_HISTORY);
        // 오늘 주문 이미 존재 (SELL은 PLACED, BUY는 PLANNED)
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any()))
                .thenReturn(List.of(existingSell, existingBuy));
        // BUY 잔고 유효 ($22 < $1000)
        when(orderStore.findPlannedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any()))
                .thenReturn(List.of(existingBuy)); // PLANNED BUY만
        // PLACED SELL 조회 (placeAll에서 prePlacedSells)
        lenient().when(orderStore.findPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any()))
                .thenReturn(List.of(existingSell));
        when(brokerOrderPort.place(any(), eq(ACCOUNT_REF))).thenReturn(brokerResult(placedBuy.externalOrderId()));
        givenNoExecutions();

        service.placeClose(List.of(CONTEXT), TODAY);

        // 재계산은 했지만 saveAll은 없음
        verify(orderStore, never()).saveAll(any());
        // BUY 접수
        verify(brokerOrderPort).place(any(), eq(ACCOUNT_REF));
        // 잔고 충분 — 사용자 알람 없음
        verify(eventPublisher, never()).publishEvent(any(InsufficientBalanceEvent.class));
    }

    // ── executeBatch 테스트 ────────────────────────────────────────────────────

    @Test
    void executeBatch_fetchesPricesTwice_startAndClose_notPerCycle() throws InterruptedException {
        // 두 전략이 같은 ticker → currentPrices() 1회(계획·접수 공용), 확정 일봉 confirmedBars() 1회(종가)
        Strategy strategy2 = aStrategy().accountId(ACCOUNT.id()).build();
        StrategyCycle cycle2 = cycleOf(strategy2, "1000.00");
        CyclePosition history2 = aCyclePosition()
                .id(null)
                .strategyCycleId(cycle2.id())
                .deposit(new BigDecimal("1000.00"))
                .closingPrice(new BigDecimal("20.00"))
                .avgPrice(new BigDecimal("20.00"))
                .holdings(BigDecimal.valueOf(10))
                .build();
        Order existingFirst = placedOrder(ACCOUNT, STRATEGY_CYCLE);
        Order existingSecond = placedOrder(ACCOUNT, cycle2);

        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        when(tossPricePort.currentPrices(eq(ACCOUNT_REF), anyCollection())).thenReturn(Map.of(StrategyTicker.SOXL, PRICE));
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        givenMarketOpen();
        givenLedger(STRATEGY, NORMAL_HISTORY);
        givenLedger(strategy2, history2);
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any())).thenReturn(List.of(existingFirst));
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(cycle2.id()), any())).thenReturn(List.of(existingSecond));
        when(orderStore.findPlannedByCycleAndDate(any(), any())).thenReturn(List.of());
        lenient().when(orderStore.findPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any())).thenReturn(List.of(existingFirst));
        lenient().when(orderStore.findPlacedByCycleAndDate(eq(cycle2.id()), any())).thenReturn(List.of(existingSecond));
        givenNoExecutions();

        placeAndReport(List.of(
                CONTEXT,
                new BatchContext(strategy2, cycle2, ACCOUNT, USER)
        ), TODAY);

        verify(marketData).closesBefore(anyCollection(), any(LocalDate.class)); // 전일종가(Phase A) 1회
        verify(tossPricePort).currentPrices(eq(ACCOUNT_REF), anyCollection()); // 배치당 1회 — 사이클별·접수 직전 재조회 없음
        verify(marketData).confirmedBars(anyCollection(), any(LocalDate.class));         // 종가(PostClose) 1회
    }

    @Test
    void executeBatch_placementCapUsesBatchPrice_withoutRefetch() throws InterruptedException {
        // 앞선 실행이 저장한 BUY가 남아 있는 재실행 — 접수 단계의 재캡이 그 주문을 배치 가격으로 다시 본다.
        // 두 번째 조회 가격을 다르게 둬 접수가 배치 시작 때 읽은 가격만 쓰는지 본다
        BigDecimal startPrice = new BigDecimal("10.00");       // 배치 시작 때 읽은 현재가 — cap 10.50
        BigDecimal prevClose = new BigDecimal("45.00");
        BigDecimal laterPrice = new BigDecimal("50.00");       // 다시 읽으면 나올 가격 — cap 52.50이라 보정이 없어진다
        BigDecimal plannedBuyPrice = new BigDecimal("40.00");

        Order template = template().price(plannedBuyPrice).build().withLeg("TEST_REFRESH_BUY");
        UUID plannedId = UUID.randomUUID();
        Order planned = savedOrder(STRATEGY_CYCLE).id(plannedId).price(plannedBuyPrice).build().withLeg("TEST_REFRESH_BUY");
        Order placedOrder = template().price(plannedBuyPrice).status(OrderStatus.PLACED).externalOrderId("ORD-REFRESH").build();

        givenStartPrice(StrategyTicker.SOXL, startPrice, prevClose);
        when(tossPricePort.currentPrices(eq(ACCOUNT_REF), anyCollection()))
                .thenReturn(Map.of(StrategyTicker.SOXL, startPrice))
                .thenReturn(Map.of(StrategyTicker.SOXL, laterPrice));
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        givenMarketOpen();
        givenLedger(STRATEGY, NORMAL_HISTORY);
        givenInfinitePlan(template);
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any(LocalDate.class)))
                .thenReturn(List.of(planned));
        when(orderStore.findPlannedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any(LocalDate.class)))
                .thenReturn(List.of(planned));
        when(brokerOrderPort.place(any(), eq(ACCOUNT_REF))).thenReturn(brokerResult(placedOrder.externalOrderId()));
        givenNoExecutions();

        service.placeClose(List.of(CONTEXT), TODAY);

        verify(tossPricePort).currentPrices(eq(ACCOUNT_REF), anyCollection());
        // 10.00 × 1.05 — 계획 1회 + 접수 재캡 1회(접수가 laterPrice를 쓰면 캡을 넘지 않아 1회로 준다)
        verify(infiniteStrategy, times(2)).buildCappedBuyOrders(any(), any(), anyList(), eq(new BigDecimal("10.50")));
    }

    @Test
    void executeBatch_oneCycleFails_continuesWithNextAndNotifiesAdmin() throws InterruptedException {
        // STRATEGY → 예외 발생, strategy2 → 정상 실행
        Strategy strategy2 = aStrategy().accountId(ACCOUNT.id()).ticker(StrategyTicker.TQQQ).build();
        StrategyCycle cycle2 = cycleOf(strategy2, "1000.00");
        CyclePosition history2 = aCyclePosition()
                .id(null)
                .strategyCycleId(cycle2.id())
                .deposit(new BigDecimal("1000.00"))
                .closingPrice(new BigDecimal("20.00"))
                .avgPrice(new BigDecimal("20.00"))
                .holdings(BigDecimal.valueOf(10))
                .build();
        Order existingSecond = placedOrder(ACCOUNT, cycle2);

        stubStartSnapshots(ACCOUNT_REF, Map.of(StrategyTicker.SOXL, new PriceSnapshot(PRICE, PRICE), StrategyTicker.TQQQ, new PriceSnapshot(PRICE, PRICE)));
        lenient().when(marketData.confirmedBars(anyCollection(), any(LocalDate.class))).thenReturn(bars(Map.of(StrategyTicker.SOXL, PRICE, StrategyTicker.TQQQ, PRICE)));
        // STRATEGY: 잔고 조회에서 예외
        givenMarketOpen();
        RuntimeException ex = new RuntimeException("잔고 조회 오류");
        when(cyclePositionStore.findLatestOneByStrategyId(STRATEGY.id())).thenThrow(ex);
        givenLedger(strategy2, history2);
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(cycle2.id()), any())).thenReturn(List.of(existingSecond));
        when(orderStore.findPlannedByCycleAndDate(any(), any())).thenReturn(List.of());
        lenient().when(orderStore.findPlacedByCycleAndDate(eq(cycle2.id()), any())).thenReturn(List.of(existingSecond));
        givenNoExecutions();

        placeAndReport(List.of(
                CONTEXT,
                new BatchContext(strategy2, cycle2, ACCOUNT, USER)
        ), TODAY);

        // 계획과 리포트 준비에서 한 번씩 — INFINITE는 계획이 실패한 날도 리포트 대상이다
        verify(eventPublisher, times(2)).publishEvent(argThat((Object ev) -> ev instanceof TradingErrorEvent tee
                && tee.message().equals(ex.getMessage())));
        // strategy2는 정상 실행 → cyclePositionStore.save 호출 확인
        verify(cyclePositionStore, atLeastOnce()).save(any());
    }

    @Test
    void executeBatch_getPricesFails_cycleFailsAndNotifiesAdmin() throws InterruptedException {
        when(tossPricePort.currentPrices(eq(ACCOUNT_REF), anyCollection())).thenThrow(new RuntimeException("API 오류"));
        // 계좌 현재가 실패 → 대체 없이 snapshot 제외 → 가격이 필요한 전략(INFINITE)은 계획 전에 제외
        givenMarketOpen();

        service.placeClose(List.of(CONTEXT), TODAY);

        verify(marketData, never()).latestPrices(any()); // 다른 출처로 대체하지 않는다
        // 관리자에겐 시세 조회 실패 1건만(전략별 실패 알림 없음), 사용자에겐 계좌·종목만 담은 1건
        verify(eventPublisher, times(1)).publishEvent(any(TradingErrorEvent.class));
        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingProblemEvent tee
                && USER.userId().equals(tee.userId()) && tee.message().contains("현재가를 받지 못해 마감 주문을")));
        verify(cyclePositionStore, never()).findLatestOneByStrategyId(any()); // 잔고 조회 전에 빠진다
        verify(orderStore, never()).saveAll(anyList());
        verify(batchRunStore).recordPhase(TradingBatchJob.CLOSE, TODAY, TradingBatchPhase.PLACED); // 주문 0건이어도 리버스모드 전이를 리포트가 이어받는다
    }

    // 개장 배치만 현재가를 못 받은 날도 마감 주문은 나간다 — 사용자 문구가 어느 배치인지 밝힌다
    @Test
    void placeOpen_priceFetchFails_userMessageNamesOpenBatch() throws InterruptedException {
        when(tossPricePort.currentPrices(eq(ACCOUNT_REF), anyCollection())).thenThrow(new RuntimeException("API 오류"));
        givenMarketOpen();

        service.placeOpen(List.of(CONTEXT), OPEN_TRADE_DATE);

        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingProblemEvent tee
                && USER.userId().equals(tee.userId()) && tee.message().contains("현재가를 받지 못해 개장 주문을")));
        verify(brokerOrderPort, never()).place(any(), any());
    }

    // PRIVACY는 개장 주문이 없다 — 개장 배치에서 현재가가 실패해도 사용자에게 "주문을 내지 않았다"고 알리지 않는다
    @Test
    void placeOpen_priceFetchFails_privacyUserNotNotified() throws InterruptedException {
        Strategy privacy = aStrategy().accountId(ACCOUNT.id()).type(StrategyType.PRIVACY).build();
        when(tossPricePort.currentPrices(eq(ACCOUNT_REF), anyCollection())).thenThrow(new RuntimeException("API 오류"));
        givenMarketOpen();

        service.placeOpen(List.of(new BatchContext(privacy, STRATEGY_CYCLE, ACCOUNT, USER)), OPEN_TRADE_DATE);

        verify(eventPublisher, never()).publishEvent(argThat((Object ev) -> ev instanceof TradingProblemEvent tee
                && USER.userId().equals(tee.userId())));
        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingErrorEvent tee
                && tee.message().contains("현재가 조회 실패")));
    }

    // 보유 중 INFINITE가 현재가 없이 BUY를 캡 없이 저장·접수하던 회귀 — 전략이 계획 전에 빠져야 한다
    @Test
    void executeBatch_priceFetchFails_holdingInfinite_skipsWithoutPlacingUncappedBuys() throws InterruptedException {
        Order template = anOrder().id(null).accountId(null).strategyCycleId(null)
                .tradeDate(LocalDate.now(FIXED)).quantity(BigDecimal.ONE).price(new BigDecimal("30.00"))
                .build().withLeg("TEST_NORMAL_BUY");
        lenient().when(infiniteStrategy.buildOrders(any(InfinitePosition.class), any(LocalDate.class))).thenReturn(List.of(template.toPlanned()));
        lenient().when(cyclePositionStore.findLatestOneByStrategyId(STRATEGY.id())).thenReturn(Optional.of(NORMAL_HISTORY));
        when(tossPricePort.currentPrices(eq(ACCOUNT_REF), anyCollection())).thenThrow(new RuntimeException("API 오류"));
        lenient().when(marketData.closesBefore(anyCollection(), any(LocalDate.class))).thenReturn(Map.of(StrategyTicker.SOXL, PRICE));
        givenMarketOpen();

        service.placeClose(List.of(CONTEXT), TODAY);

        verify(infiniteStrategy, never()).buildOrders(any(), any());
        verify(orderStore, never()).saveAll(anyList());
        verify(brokerOrderPort, never()).place(any(), any());
    }

    // 지난 거래일 리포트가 끝나지 않아 그날 체결이 원장에 없는 전략은 계획하지 않는다 — 낡은 원장으로 주문하지 않게
    @Test
    void executeBatch_unreportedPastDay_excludesStrategyAndAlerts() throws InterruptedException {
        when(batchRunStore.findUnreportedBefore(TODAY)).thenReturn(List.of(new UnreportedDay(STRATEGY.id(), TODAY.minusDays(1))));
        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        givenMarketOpen();

        service.placeClose(List.of(CONTEXT), TODAY);

        verify(cyclePositionStore, never()).findLatestOneByStrategyId(any()); // 계획(잔고 조회) 전에 빠진다
        verify(orderStore, never()).saveAll(anyList());
        verify(brokerOrderPort, never()).place(any(), any());
        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingErrorEvent tee
                && tee.message().startsWith("[리포트 미반영 전략 제외]")));
        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingProblemEvent tee
                && USER.userId().equals(tee.userId()) && tee.message().contains("장부에 반영되지 않아")));
    }

    // 다른 전략만 미리포트면 이 전략은 평소대로 계획한다
    @Test
    void executeBatch_unreportedPastDay_otherStrategyStillPlans() throws InterruptedException {
        when(batchRunStore.findUnreportedBefore(TODAY)).thenReturn(List.of(new UnreportedDay(UUID.randomUUID(), TODAY.minusDays(1))));
        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        givenMarketOpen();
        givenLedger(STRATEGY, NORMAL_HISTORY);

        service.placeClose(List.of(CONTEXT), TODAY);

        verify(cyclePositionStore).findLatestOneByStrategyId(STRATEGY.id());
        verify(eventPublisher, never()).publishEvent(argThat((Object ev) -> ev instanceof TradingErrorEvent tee
                && tee.message().startsWith("[리포트 미반영 전략 제외]")));
    }

    // 계획에서 빠진 전략에 개장 선접수 주문이 있으면 접수 단계는 PLACED로 끝나 마감 리포트가 그 체결을 이어받는다
    @Test
    void executeBatch_priceFetchFails_existingPlacedOrder_leavesPlacedForReport() throws InterruptedException {
        when(tossPricePort.currentPrices(eq(ACCOUNT_REF), anyCollection())).thenThrow(new RuntimeException("API 오류"));
        givenMarketOpen();
        // 주문이 있어야만 리포트하는 종류(PRIVACY)로 확인한다
        Strategy privacy = aStrategy().id(STRATEGY.id()).accountId(ACCOUNT.id()).type(StrategyType.PRIVACY).build();
        Order openSell = anOrder().accountId(ACCOUNT.id()).strategyCycleId(STRATEGY_CYCLE.id())
                .tradeDate(TODAY).externalOrderId("ORD-OPEN").status(OrderStatus.PLACED).build().withLeg("TEST_OPEN_SELL");
        lenient().when(orderStore.findCurrentLedgerOrders(STRATEGY.id(), TODAY)).thenReturn(List.of(openSell)); // 지난 거래일 조회와 인자가 달라 lenient

        service.placeClose(List.of(new BatchContext(privacy, STRATEGY_CYCLE, ACCOUNT, USER)), TODAY);

        verify(brokerOrderPort, never()).place(any(), any());
        verify(batchRunStore).recordPhase(TradingBatchJob.CLOSE, TODAY, TradingBatchPhase.PLACED);
        verify(batchRunStore, never()).recordPhase(TradingBatchJob.CLOSE, TODAY, TradingBatchPhase.DONE);
    }

    // ── 주식분할 차단 ─────────────────────────────────

    // 이 검사에서 막힌 전략 제외 — BLOCKED: 분할 반영 대기, PRICE: 증권사 현재가 이상
    enum SplitStage { BLOCKED, PRICE }

    private void givenSplitExcluded(SplitStage stage, BatchContext excluded) {
        org.mockito.stubbing.Answer<List<BatchContext>> without = inv -> inv.<List<BatchContext>>getArgument(0).stream().filter(ctx -> !ctx.equals(excluded)).toList();
        if (stage == SplitStage.BLOCKED) doAnswer(without).when(splitGuard).excludeBlocked(any(), any(), any());
        else doAnswer(without).when(splitGuard).excludeAbnormalPrices(any(), any(), any());
    }

    @ParameterizedTest
    @EnumSource(SplitStage.class)
    void 분할_대기_전략은_개장_마감_모두_계획하지_않는다(SplitStage stage) throws InterruptedException {
        BatchContext other = new BatchContext(TQQQ_STRATEGY, TQQQ_CYCLE, ACCOUNT, USER);
        givenSplitExcluded(stage, CONTEXT);
        givenMarketOpen();
        lenient().when(cyclePositionStore.findLatestOneByStrategyId(any())).thenReturn(Optional.of(NORMAL_HISTORY));
        stubStartSnapshots(ACCOUNT_REF, Map.of(StrategyTicker.SOXL, new PriceSnapshot(PRICE, PRICE), StrategyTicker.TQQQ, new PriceSnapshot(PRICE, PRICE)));

        service.placeOpen(List.of(CONTEXT, other), OPEN_TRADE_DATE);
        service.placeClose(List.of(CONTEXT, other), TODAY);

        verify(splitGuard).excludeBlocked(List.of(CONTEXT, other), OPEN_TRADE_DATE, "개장 배치");
        verify(splitGuard).excludeBlocked(List.of(CONTEXT, other), TODAY, "마감 배치");
        verify(candidatePlanner).collectOpenCandidates(eq(List.of(other)), any(), any(), any());
        verify(candidatePlanner).planAll(eq(List.of(other)), any(), any(), any());
    }

    @ParameterizedTest
    @EnumSource(SplitStage.class)
    void 분할_대기_전략의_저장된_PLANNED_주문도_접수하지_않는다(SplitStage stage) throws InterruptedException {
        // 접수 전에 끊긴 배치를 재기동이나 관리자가 다시 실행한 경우 — 다른 전략의 주문은 나간다
        BatchContext other = new BatchContext(TQQQ_STRATEGY, TQQQ_CYCLE, ACCOUNT, USER);
        Order blocked = savedOrder(STRATEGY_CYCLE).timing(OrderTiming.AT_OPEN).price(PRICE).build().withLeg("TEST_BLOCKED");
        Order allowed = savedOrder(TQQQ_CYCLE).ticker(StrategyTicker.TQQQ).timing(OrderTiming.AT_OPEN).price(PRICE).build().withLeg("TEST_ALLOWED");
        for (Order order : List.of(blocked, allowed)) {
            lenient().when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(order.strategyCycleId()), any())).thenReturn(List.of(order));
            lenient().when(orderStore.findPlannedByCycleAndDate(eq(order.strategyCycleId()), any())).thenReturn(List.of(order));
            lenient().when(orderStore.findAtOpenPlannedByCycleAndDate(eq(order.strategyCycleId()), any())).thenReturn(List.of(order));
        }
        lenient().when(cyclePositionStore.findLatestOneByStrategyId(any())).thenReturn(Optional.of(NORMAL_HISTORY));
        lenient().when(brokerOrderPort.place(any(), any())).thenReturn(brokerResult("ORD-SPLIT"));
        stubStartSnapshots(ACCOUNT_REF, Map.of(StrategyTicker.SOXL, new PriceSnapshot(PRICE, PRICE), StrategyTicker.TQQQ, new PriceSnapshot(PRICE, PRICE)));
        givenSplitExcluded(stage, CONTEXT);
        givenMarketOpen();

        service.placeOpen(List.of(CONTEXT, other), OPEN_TRADE_DATE);
        service.placeClose(List.of(CONTEXT, other), TODAY);

        verify(brokerOrderPort, times(2)).place(eq(instructionOf(allowed)), eq(ACCOUNT_REF));
        verify(brokerOrderPort, never()).place(eq(instructionOf(blocked)), any());
        verify(orderStore, never()).findSubmittingByCycleAndDate(eq(STRATEGY_CYCLE.id()), any()); // 결과 불명 주문의 재요청도 하지 않는다
    }

    @ParameterizedTest
    @EnumSource(SplitStage.class)
    void 전량_제외된_개장_배치는_알림_없이_DONE으로_끝난다(SplitStage stage) throws InterruptedException {
        givenSplitExcluded(stage, CONTEXT);
        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        givenMarketOpen();

        service.placeOpen(List.of(CONTEXT), OPEN_TRADE_DATE);

        verify(tradingUserProfilePort, never()).findAllActive(); // 장 시작 알림
        verify(batchRunStore, never()).recordPhase(TradingBatchJob.OPEN, OPEN_TRADE_DATE, TradingBatchPhase.PLACING);
        verify(batchRunStore).recordPhase(TradingBatchJob.OPEN, OPEN_TRADE_DATE, TradingBatchPhase.DONE);
    }

    @ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"BLOCKED,true", "BLOCKED,false", "PRICE,true", "PRICE,false"})
    void 전량_제외된_마감_배치는_정지_리포트_규칙대로_마무리한다(SplitStage stage, boolean withPaused) throws InterruptedException {
        // 주문이 없으면 리포트하지 않는 종류로 확인한다
        Strategy privacy = aStrategy().accountId(ACCOUNT.id()).type(StrategyType.PRIVACY).build();
        BatchContext blocked = new BatchContext(privacy, cycleOf(privacy, "1000.00"), ACCOUNT, USER);
        givenSplitExcluded(stage, blocked);
        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        givenMarketOpen();

        service.placeClose(withPaused ? List.of(blocked, new BatchContext(PAUSED, PAUSED_CYCLE, ACCOUNT, USER)) : List.of(blocked), TODAY);

        verify(batchRunStore).recordPhase(TradingBatchJob.CLOSE, TODAY, withPaused ? TradingBatchPhase.PLACED : TradingBatchPhase.DONE);
        verify(batchRunStore, never()).recordPhase(TradingBatchJob.CLOSE, TODAY, withPaused ? TradingBatchPhase.DONE : TradingBatchPhase.PLACED);
        verify(eventPublisher, never()).publishEvent(argThat((Object ev) -> ev instanceof TradingErrorEvent)); // 남은 PRIVACY 전략이 없으면 기준표도 보지 않는다
    }

    @Test
    void 분할로_빠진_전략의_개장_주문은_마감_리포트가_이어받는다() throws InterruptedException {
        Strategy privacy = aStrategy().accountId(ACCOUNT.id()).type(StrategyType.PRIVACY).build();
        BatchContext blocked = new BatchContext(privacy, cycleOf(privacy, "1000.00"), ACCOUNT, USER);
        Order placed = savedOrder(blocked.currentCycle()).status(OrderStatus.PLACED).externalOrderId("ORD-OPEN").build().withLeg("TEST_OPEN");
        lenient().when(orderStore.findCurrentLedgerOrders(privacy.id(), TODAY)).thenReturn(List.of(placed));
        givenSplitExcluded(SplitStage.BLOCKED, blocked);
        givenMarketOpen();

        service.placeClose(List.of(blocked), TODAY);

        verify(batchRunStore).recordPhase(TradingBatchJob.CLOSE, TODAY, TradingBatchPhase.PLACED);
    }

    @Test
    void 분할_검사는_미리포트_제외_다음에_돈다() throws InterruptedException {
        BatchContext behind = new BatchContext(TQQQ_STRATEGY, TQQQ_CYCLE, ACCOUNT, USER);
        when(batchRunStore.findUnreportedBefore(any())).thenReturn(List.of(new UnreportedDay(TQQQ_STRATEGY.id(), TODAY.minusDays(1))));
        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        givenLedger(STRATEGY, NORMAL_HISTORY);
        givenMarketOpen();

        service.placeOpen(List.of(CONTEXT, behind), OPEN_TRADE_DATE);
        service.placeClose(List.of(CONTEXT, behind), TODAY);

        InOrder order = inOrder(batchRunStore, splitGuard, tossPricePort, candidatePlanner);
        for (boolean open : List.of(true, false)) {
            LocalDate tradeDate = open ? OPEN_TRADE_DATE : TODAY;
            order.verify(batchRunStore).findUnreportedBefore(tradeDate);
            order.verify(splitGuard).excludeBlocked(eq(List.of(CONTEXT)), eq(tradeDate), any());
            order.verify(tossPricePort).currentPrices(any(), any()); // 시세는 보정을 맞춘 뒤에 읽는다
            order.verify(splitGuard).excludeAbnormalPrices(eq(List.of(CONTEXT)), any(), eq(tradeDate));
            order.verify(splitGuard).screenPrivacyBase(any(), eq(tradeDate), any());
            if (open) order.verify(candidatePlanner).collectOpenCandidates(any(), any(), any(), any());
            else order.verify(candidatePlanner).planAll(any(), any(), any(), any());
        }
    }

    @ParameterizedTest
    @EnumSource(SplitStage.class)
    void 마감_배치에서_발견하면_남은_개장_주문_수를_알린다(SplitStage stage) throws InterruptedException {
        List<Order> open = List.of(savedOrder(STRATEGY_CYCLE).status(OrderStatus.PLACED).externalOrderId("ORD-1").build(),
                savedOrder(STRATEGY_CYCLE).status(OrderStatus.SUBMITTING).build(), savedOrder(STRATEGY_CYCLE).build());
        when(orderStore.findPlannedOrPlacedByCycleAndDate(STRATEGY_CYCLE.id(), TODAY)).thenReturn(open);
        givenSplitExcluded(stage, CONTEXT);
        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        givenMarketOpen();

        service.placeClose(List.of(CONTEXT), TODAY);

        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingErrorEvent t
                && t.message().startsWith("[주식분할 차단 전략의 남은 주문]") && t.message().contains("마감 배치") && t.message().contains("증권사에 낸 주문 2건")
                && t.message().contains("미접수 1건") && t.message().contains("SOXL")));
    }

    @Test
    void 남은_주문_수를_읽지_못해도_배치는_끝난다() throws InterruptedException {
        when(orderStore.findPlannedOrPlacedByCycleAndDate(STRATEGY_CYCLE.id(), TODAY)).thenThrow(new IllegalStateException("DB 오류"));
        givenSplitExcluded(SplitStage.BLOCKED, CONTEXT);
        givenMarketOpen();

        service.placeClose(List.of(CONTEXT), TODAY);

        verify(batchRunStore).recordPhase(TradingBatchJob.CLOSE, TODAY, TradingBatchPhase.PLACED);
        verify(brokerOrderPort, never()).place(any(), any());
    }

    @Test
    void 분할_전_기준표면_PRIVACY만_주문하지_않는다() throws InterruptedException {
        Strategy privacy = aStrategy().accountId(ACCOUNT.id()).type(StrategyType.PRIVACY).build();
        StrategyCycle cycle = cycleOf(privacy, "1000.00");
        PrivacyTradeBase base = new PrivacyTradeBase(UUID.randomUUID(), new BigDecimal("20.00"), 10, BigDecimal.ZERO, new BigDecimal("1000.00"),
                List.of(new PrivacyTradeBase.PrivacyTrade(TODAY, StrategyTicker.SOXL, OrderType.LIMIT, OrderDirection.SELL, 10, new BigDecimal("40.00"))));
        when(privacyTradePort.findTodayTrade(any())).thenReturn(Optional.of(base));
        doReturn(null).when(splitGuard).screenPrivacyBase(any(), any(), any());
        givenStartPrice(StrategyTicker.SOXL, PRICE, new BigDecimal("19.00"));
        lenient().when(cyclePositionStore.findLatestOneByStrategyId(any())).thenReturn(Optional.of(NORMAL_HISTORY));
        givenMarketOpen();
        List<BatchContext> contexts = List.of(CONTEXT, new BatchContext(privacy, cycle, ACCOUNT, USER));

        service.placeOpen(contexts, OPEN_TRADE_DATE);
        service.placeClose(contexts, TODAY);

        verify(splitGuard).screenPrivacyBase(base, OPEN_TRADE_DATE, new BigDecimal("19.00"));
        verify(splitGuard).screenPrivacyBase(base, TODAY, new BigDecimal("19.00"));
        verify(privacyStrategy, never()).buildOrders(any(), any(), any());
        verify(infiniteStrategy, times(2)).buildOrders(any(InfinitePosition.class), any(LocalDate.class));
        verify(eventPublisher, times(1)).publishEvent(argThat((Object ev) -> ev instanceof TradingProblemEvent)); // 마감 배치의 PRIVACY 1건뿐
    }

    @Test
    void 전일종가를_현재가로_대체했으면_기준표_검사에_넘기지_않는다() throws InterruptedException {
        Strategy privacy = aStrategy().accountId(ACCOUNT.id()).type(StrategyType.PRIVACY).build();
        PrivacyTradeBase base = new PrivacyTradeBase(UUID.randomUUID(), new BigDecimal("20.00"), 10, BigDecimal.ZERO, new BigDecimal("1000.00"),
                List.of(new PrivacyTradeBase.PrivacyTrade(TODAY, StrategyTicker.SOXL, OrderType.LIMIT, OrderDirection.SELL, 10, new BigDecimal("25.00"))));
        when(privacyTradePort.findTodayTrade(any())).thenReturn(Optional.of(base));
        when(tossPricePort.currentPrices(eq(ACCOUNT_REF), anyCollection())).thenReturn(Map.of(StrategyTicker.SOXL, PRICE)); // 전일종가는 없음
        lenient().when(cyclePositionStore.findLatestOneByStrategyId(any())).thenReturn(Optional.of(NORMAL_HISTORY));
        givenMarketOpen();

        service.placeClose(List.of(new BatchContext(privacy, cycleOf(privacy, "1000.00"), ACCOUNT, USER)), TODAY);

        verify(splitGuard).screenPrivacyBase(base, TODAY, null);
    }

    // ── 주식분할 반영 대기 전략의 마감 리포트 ──

    private static final String SPLIT_DEFER_ALERT = "[마감 리포트 보류] [SOXL] 분할 반영 대기(미체결 지정가 주문은 리포트할 때까지 취소하지 않습니다) — 매시 정각 5분에 리포트를 다시 시도합니다";

    // 오늘 거래일이 분할일 이후이고 원장은 분할 전인 전략
    private void givenSplitPending(BatchContext ctx) {
        when(splitGuard.pendingAsOf(eq(ctx.strategy().ticker()), argThat(ids -> ids != null && ids.contains(ctx.strategy().id())), eq(TODAY)))
                .thenReturn(Set.of(ctx.strategy().id()));
    }

    private void verifyNothingReported() {
        verify(tossExecutionPort, never()).getExecutions(any(), any(), any(), any());
        verify(brokerOrderPort, never()).cancel(any(), any());
        verify(cyclePositionStore, never()).save(any());
        verify(batchRunStore, never()).markReported(any(), any());
        verify(vrRolloverService, never()).rollIfDue(any(), any(), any());
    }

    // 주문이 없어도 매일 리포트하는 두 전략 모두 같다
    @ParameterizedTest
    @EnumSource(value = StrategyType.class, names = {"VR", "INFINITE"})
    void 분할_대기_VR은_주문이_없으면_리포트를_건너뛴다(StrategyType type) throws InterruptedException {
        Strategy strategy = aStrategy().accountId(ACCOUNT.id()).type(type).build();
        BatchContext ctx = new BatchContext(strategy, cycleOf(strategy, "1000.00"), ACCOUNT, USER);
        // 차단 전에 저장만 된 주문은 증권사에 없다
        when(orderStore.findCurrentLedgerOrders(strategy.id(), TODAY)).thenReturn(List.of(savedOrder(ctx.currentCycle()).orderLeg("TEST_PLANNED").build()));
        lenient().when(cyclePositionStore.findLatestOneByStrategyId(strategy.id())).thenReturn(Optional.of(NORMAL_HISTORY));
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        givenNoExecutions();
        givenSplitPending(ctx);

        assertThat(service.reportClose(List.of(ctx), TODAY, true, true)).isEmpty();

        verifyNothingReported();
        verify(batchRunStore).recordPhase(TradingBatchJob.CLOSE, TODAY, TradingBatchPhase.DONE);
        verify(eventPublisher, never()).publishEvent(any(TradingErrorEvent.class));
        verify(tradingUserProfilePort, never()).findAllActive(); // 리포트할 활성 전략이 없으면 장 마감 알림도 없다
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void 분할_대기_전략에_접수_주문이_있으면_리포트를_미루고_PLACED로_남긴다(boolean retry) throws InterruptedException {
        List<BatchContext> contexts = stubActiveReportTarget();
        givenSplitPending(CONTEXT);

        assertThat(service.reportClose(contexts, TODAY, !retry, retry)).containsExactly(StrategyTicker.SOXL);

        verifyNothingReported();
        verify(batchRunStore, never()).recordPhase(TradingBatchJob.CLOSE, TODAY, TradingBatchPhase.DONE);
        // 첫 실행은 재시도가 예약되므로 알리지 않는다(확정 종가 보류와 같은 규칙)
        verify(eventPublisher, times(retry ? 1 : 0)).publishEvent(any(TradingErrorEvent.class));
        if (retry) verify(eventPublisher).publishEvent(new TradingErrorEvent(SPLIT_DEFER_ALERT));
    }

    // 환산 뒤 결과 불명 주문의 번호를 정정하면 접수가 끝나지 않은 날(STARTED)에도 리포트 대상이 된다
    @ParameterizedTest
    @EnumSource(value = TradingBatchPhase.class, names = {"PLACED", "STARTED"})
    void 원장이_이미_환산됐으면_분할_전_거래일_리포트를_미룬다(TradingBatchPhase phase) throws InterruptedException {
        List<BatchContext> contexts = stubActiveReportTarget();
        when(batchRunStore.findPhase(TradingBatchJob.CLOSE, TODAY)).thenReturn(Optional.of(phase));
        when(splitGuard.convertedAfter(List.of(STRATEGY.id()), TODAY)).thenReturn(Set.of(STRATEGY.id()));

        assertThat(service.reportClose(contexts, TODAY, false, true)).containsExactly(StrategyTicker.SOXL);

        verifyNothingReported();
        verify(batchRunStore, never()).recordPhase(TradingBatchJob.CLOSE, TODAY, TradingBatchPhase.DONE);
        verify(eventPublisher).publishEvent(new TradingErrorEvent(
                "[마감 리포트 보류] [SOXL] 분할 전 거래일인데 원장이 이미 분할 뒤 기준(미체결 지정가 주문은 리포트할 때까지 취소하지 않습니다) — 매시 정각 5분에 리포트를 다시 시도합니다"));
    }

    // 주문이 없어도 매일 행을 쌓는 전략은 건너뛰지 않고 미룬다 — 관리자가 그날을 닫아야 끝난다
    @Test
    void 원장이_이미_환산됐으면_주문이_없어도_미룬다() throws InterruptedException {
        Strategy vr = aStrategy().accountId(ACCOUNT.id()).type(StrategyType.VR).build();
        when(splitGuard.convertedAfter(List.of(vr.id()), TODAY)).thenReturn(Set.of(vr.id()));
        lenient().when(splitGuard.pendingAsOf(any(), any(), any())).thenReturn(Set.of(vr.id())); // 두 번째 분할이 대기 중이어도 같다

        assertThat(service.reportClose(List.of(new BatchContext(vr, cycleOf(vr, "1000.00"), ACCOUNT, USER)), TODAY, false, true))
                .containsExactly(StrategyTicker.SOXL);

        verifyNothingReported();
        verify(batchRunStore, never()).recordPhase(TradingBatchJob.CLOSE, TODAY, TradingBatchPhase.DONE);
    }

    // 접수 도중 끊긴 주문은 체결됐을 수 있다 — 건너뛰고 DONE을 남기면 정정한 뒤 리포트가 다시 돌지 않는다
    @Test
    void 분할_대기_전략에_결과_불명_주문만_있어도_미룬다() throws InterruptedException {
        when(orderStore.findCurrentLedgerOrders(STRATEGY.id(), TODAY)).thenReturn(List.of(
                savedOrder(STRATEGY_CYCLE).orderLeg("TEST_SUBMITTING").status(OrderStatus.SUBMITTING).build()));
        givenSplitPending(CONTEXT);

        assertThat(service.reportClose(List.of(CONTEXT), TODAY, false, true)).containsExactly(StrategyTicker.SOXL);

        verifyNothingReported();
        verify(eventPublisher).publishEvent(new TradingErrorEvent(SPLIT_DEFER_ALERT));
        verify(batchRunStore, never()).recordPhase(TradingBatchJob.CLOSE, TODAY, TradingBatchPhase.DONE);
    }

    // 대기 기록은 전날 마감 순간에 이미 생긴다 — 거래일을 넘겨 묻고, 그날이 분할 전이면 그대로 리포트한다
    @Test
    void 분할_전날_거래일_리포트는_미루지_않는다() throws InterruptedException {
        List<BatchContext> contexts = stubActiveReportTarget();
        lenient().when(splitGuard.pendingIds(any(), any())).thenReturn(Set.of(STRATEGY.id()));
        lenient().when(splitGuard.pendingAsOf(any(), any(), eq(TODAY.plusDays(1)))).thenReturn(Set.of(STRATEGY.id()));

        assertThat(service.reportClose(contexts, TODAY, false, true)).isEmpty();

        verify(batchRunStore).markReported(TODAY, STRATEGY.id());
        verify(splitGuard).pendingAsOf(StrategyTicker.SOXL, List.of(STRATEGY.id()), TODAY);
    }

    @Test
    void 환산_뒤_재시도하면_분할일_체결이_환산된_원장에_더해진다() throws InterruptedException {
        BigDecimal fillPrice = new BigDecimal("52.00");
        List<BatchContext> contexts = stubActiveReportTarget();
        CyclePosition before = aCyclePosition().strategyCycleId(STRATEGY_CYCLE.id()).deposit(new BigDecimal("1000.00"))
                .closingPrice(new BigDecimal("100.00")).avgPrice(new BigDecimal("100.00")).holdings(new BigDecimal("100")).build();
        CyclePosition converted = aCyclePosition().strategyCycleId(STRATEGY_CYCLE.id()).deposit(new BigDecimal("1000.00"))
                .closingPrice(new BigDecimal("50.00")).avgPrice(new BigDecimal("50.00")).holdings(new BigDecimal("200")).build();
        lenient().when(cyclePositionStore.findLatestOne(STRATEGY_CYCLE.id())).thenReturn(Optional.of(before));
        lenient().when(tossExecutionPort.getExecutions(any(), any(), any(), eq(ACCOUNT_REF))).thenReturn(List.of(
                new Execution(TODAY, StrategyTicker.SOXL, OrderDirection.BUY, 10, fillPrice, fillPrice.multiply(BigDecimal.TEN), "ORD-A")));
        when(splitGuard.pendingAsOf(any(), any(), eq(TODAY))).thenReturn(Set.of(STRATEGY.id()), Set.of());

        service.reportClose(contexts, TODAY, true, false);
        verify(cyclePositionStore, never()).save(any());
        when(cyclePositionStore.findLatestOne(STRATEGY_CYCLE.id())).thenReturn(Optional.of(converted));
        assertThat(service.reportClose(contexts, TODAY, false, true)).isEmpty();

        ArgumentCaptor<CyclePosition> saved = ArgumentCaptor.forClass(CyclePosition.class);
        verify(cyclePositionStore).save(saved.capture());
        assertThat(saved.getValue().holdings()).isEqualByComparingTo("210");
        assertThat(saved.getValue().avgPrice()).isEqualTo(new BigDecimal("50.10"));
        assertThat(saved.getValue().deposit()).isEqualByComparingTo("480.00");
        verify(batchRunStore).recordPhase(TradingBatchJob.CLOSE, TODAY, TradingBatchPhase.DONE);
    }

    // 어느 전략이 대기 중인지 모르면 그 종목은 리포트하지도, 건너뛰어 완료로 만들지도 않는다. 다른 종목은 그대로 리포트한다
    @Test
    void 분할_대기_여부를_읽지_못하면_그_종목의_리포트를_미룬다() throws InterruptedException {
        List<BatchContext> contexts = new java.util.ArrayList<>(stubActiveReportTarget());
        Strategy vr = aStrategy().accountId(ACCOUNT.id()).type(StrategyType.VR).ticker(StrategyTicker.TQQQ).build();
        contexts.add(new BatchContext(vr, cycleOf(vr, "1000.00"), ACCOUNT, USER)); // 주문 없음
        when(splitGuard.pendingAsOf(any(), any(), any())).thenAnswer(inv -> {
            if (inv.getArgument(0) == StrategyTicker.TQQQ) throw new IllegalStateException("DB 오류");
            return Set.of();
        });

        assertThat(service.reportClose(contexts, TODAY, false, true)).containsExactly(StrategyTicker.TQQQ);

        verify(batchRunStore).markReported(TODAY, STRATEGY.id());
        verify(batchRunStore, never()).markReported(TODAY, vr.id());
        verify(batchRunStore, never()).recordPhase(TradingBatchJob.CLOSE, TODAY, TradingBatchPhase.DONE);
        verify(eventPublisher).publishEvent(new TradingErrorEvent(
                "[마감 리포트 보류] [TQQQ] 분할 반영 여부 확인 실패: DB 오류(미체결 지정가 주문은 리포트할 때까지 취소하지 않습니다) — 매시 정각 5분에 리포트를 다시 시도합니다"));
    }

    // 가격 검사가 새 분할을 찾아 대기 기록을 만들 수 있으므로 대기 조회보다 먼저, 종가는 보정을 맞춘 뒤에 읽는다
    @Test
    void 리포트는_시세_보정과_분할_대기를_확인한_뒤에_종가를_읽는다() throws InterruptedException {
        List<BatchContext> contexts = stubActiveReportTarget();

        service.reportClose(contexts, TODAY, false, true);

        InOrder order = inOrder(splitGuard, marketData);
        order.verify(splitGuard).refreshPrices(argThat(tickers -> Set.copyOf(tickers).equals(Set.of(StrategyTicker.SOXL))));
        order.verify(splitGuard).pendingAsOf(any(), any(), any());
        order.verify(marketData).confirmedBars(anyCollection(), any(LocalDate.class));
    }

    // ── 사이클 재시작 정책 재등록 테스트 ─────────────────────────────────

    @Test
    void executeBatch_reinvestNone_holdingsZero_rotatesWithSameDepositAndNotifiesUser() throws InterruptedException {
        BigDecimal initDeposit = new BigDecimal("1000.00");
        Strategy reinvestNoneStrategy = aStrategy()
                .accountId(ACCOUNT.id())
                .cycleRestart(TradingFixtures.REINVEST_NONE)
                .build();
        StrategyCycle reinvestNoneCycle = aStrategyCycle()
                .strategyId(reinvestNoneStrategy.id())
                .strategyVersionId(UUID.randomUUID())
                .startAmount(initDeposit)
                .startDate(LocalDate.now(FIXED).minusDays(1))
                .build();

        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        givenMarketOpen();
        givenLedger(reinvestNoneStrategy, FRESH_HISTORY);
        // 사이클 종료 판정: 이전 포지션 holdings > 0 → 진짜 청산으로 판단 (limit 무관, CycleOrderComputer=2, Reporter=1)
        lenient().when(cyclePositionStore.findLatestByCycleId(eq(reinvestNoneCycle.id()), anyInt())).thenReturn(List.of(NORMAL_HISTORY));
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(reinvestNoneCycle.id()), any())).thenReturn(List.of(placedOrder(ACCOUNT, reinvestNoneCycle)));
        when(orderStore.findPlannedByCycleAndDate(eq(reinvestNoneCycle.id()), any())).thenReturn(List.of());
        lenient().when(orderStore.findPlacedByCycleAndDate(eq(reinvestNoneCycle.id()), any())).thenReturn(List.of(placedOrder(ACCOUNT, reinvestNoneCycle)));
        givenNoExecutions();
        // 재투자 0%는 Toss 실잔고 확인 필수 — initDeposit 이상이면 재등록

        placeAndReport(List.of(new BatchContext(reinvestNoneStrategy, reinvestNoneCycle, ACCOUNT, USER)), TODAY);

        // 재등록: StrategyCycle + CyclePosition 원자 저장이 startAmount=initDeposit으로 호출됨
        verify(cycleSnapshotCreator).createCycleAndSnapshot(
                eq(reinvestNoneStrategy.id()), any(UUID.class), eq(initDeposit), eq(PRICE));
        // 성공 알림 발송
    }

    @Test
    void executeBatch_reinvestAll_holdingsZero_fetchesMarginAndRotatesAndNotifiesUser() throws InterruptedException {
        BigDecimal marginAmount = new BigDecimal("2000.00");
        // 재투자 100%: ledgerSeed = 마지막 CyclePosition.deposit = FRESH_HISTORY.deposit = 1000
        // actualBalance(2000) >= ledgerSeed(1000) → targetSeed = 1000
        Strategy reinvestAllStrategy = aStrategy().accountId(ACCOUNT.id()).cycleRestart(CycleRestartPolicy.REINVEST_ALL).build();
        StrategyCycle reinvestAllCycle = cycleOf(reinvestAllStrategy, "500.00");
        BigDecimal expectedSeed = FRESH_HISTORY.deposit(); // 1000.00

        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        givenMarketOpen();
        givenLedger(reinvestAllStrategy, FRESH_HISTORY);
        // 사이클 종료 판정: 이전 포지션 holdings > 0 → 진짜 청산으로 판단 (limit 무관, CycleOrderComputer=2, Reporter=1)
        lenient().when(cyclePositionStore.findLatestByCycleId(eq(reinvestAllCycle.id()), anyInt())).thenReturn(List.of(NORMAL_HISTORY));
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(reinvestAllCycle.id()), any())).thenReturn(List.of(placedOrder(ACCOUNT, reinvestAllCycle)));
        when(orderStore.findPlannedByCycleAndDate(eq(reinvestAllCycle.id()), any())).thenReturn(List.of());
        lenient().when(orderStore.findPlacedByCycleAndDate(eq(reinvestAllCycle.id()), any())).thenReturn(List.of(placedOrder(ACCOUNT, reinvestAllCycle)));
        givenNoExecutions();

        placeAndReport(List.of(new BatchContext(reinvestAllStrategy, reinvestAllCycle, ACCOUNT, USER)), TODAY);

        // 재등록: 내부 원장(ledgerSeed=expectedSeed)으로 원자 저장
        verify(cycleSnapshotCreator).createCycleAndSnapshot(
                eq(reinvestAllStrategy.id()), any(UUID.class), eq(expectedSeed), eq(PRICE));
        // 성공 알림 발송
    }

    @Test
    void executeBatch_reinvestNone_belowMinRequired_rotatesWithReducedSeedAndNotifiesAdmin() throws InterruptedException {
        // PRICE=22, minRequired = 968 — 재투자 0% 시드 min(500, 원장 1000)=500 미달이어도 축소 시드로 재등록하고 관리자에게만 알린다
        Strategy reinvestNoneStrategy = aStrategy()
                .accountId(ACCOUNT.id())
                .cycleRestart(TradingFixtures.REINVEST_NONE)
                .build();
        StrategyCycle reinvestNoneCycle = cycleOf(reinvestNoneStrategy, "500.00");

        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        givenMarketOpen();
        givenLedger(reinvestNoneStrategy, FRESH_HISTORY);
        // 사이클 종료 판정: 이전 포지션 holdings > 0 → 진짜 청산으로 판단 (limit 무관, CycleOrderComputer=2, Reporter=1)
        lenient().when(cyclePositionStore.findLatestByCycleId(eq(reinvestNoneCycle.id()), anyInt())).thenReturn(List.of(NORMAL_HISTORY));
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(reinvestNoneCycle.id()), any())).thenReturn(List.of(placedOrder(ACCOUNT, reinvestNoneCycle)));
        when(orderStore.findPlannedByCycleAndDate(eq(reinvestNoneCycle.id()), any())).thenReturn(List.of());
        lenient().when(orderStore.findPlacedByCycleAndDate(eq(reinvestNoneCycle.id()), any())).thenReturn(List.of(placedOrder(ACCOUNT, reinvestNoneCycle)));
        givenNoExecutions();

        placeAndReport(List.of(new BatchContext(reinvestNoneStrategy, reinvestNoneCycle, ACCOUNT, USER)), TODAY);

        verify(cycleSnapshotCreator).createCycleAndSnapshot(
                eq(reinvestNoneStrategy.id()), any(UUID.class), eq(new BigDecimal("500.00")), eq(PRICE));
        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof SeedShortageEvent shortage
                && shortage.started() && shortage.ticker() == StrategyTicker.SOXL));
    }

    @Test
    void executeBatch_firstDayBuyFails_doesNotEndCycle() throws InterruptedException {
        // 0회차(holdings=0) 매수 실패 — 이전 포지션이 initialSnapshot(holdings=0)이므로 사이클 종료가 아님
        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        givenMarketOpen();
        givenLedger(STRATEGY, FRESH_HISTORY); // holdings=0
        // 이전 포지션도 holdings=0 (initialSnapshot) — 진짜 청산 아님
        lenient().when(cyclePositionStore.findLatestByCycleId(eq(STRATEGY_CYCLE.id()), anyInt())).thenReturn(List.of(FRESH_HISTORY));
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any())).thenReturn(List.of(placedOrder(ACCOUNT, STRATEGY_CYCLE)));
        when(orderStore.findPlannedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any())).thenReturn(List.of());
        lenient().when(orderStore.findPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any())).thenReturn(List.of(placedOrder(ACCOUNT, STRATEGY_CYCLE)));
        givenNoExecutions(); // 체결 없음

        placeAndReport(List.of(CONTEXT), TODAY);

        // 0회차 매수 실패 → 사이클 종료 처리 금지
        verify(strategyCycleStore, never()).markEnded(any(), any(), any());
        verify(eventPublisher, never()).publishEvent(any(CycleCompletedEvent.class));
        verify(strategyCycleStore, never()).save(any()); // 새 사이클 재등록도 없음
    }

    // ── VR 전략 executeBatch 테스트 ──────────────────────────────────────────────

    @Test
    void executeBatch_vrStrategy_doesNotRecreateAtOpenOrdersAtClose() throws InterruptedException {
        // VR 전략 + 사이클 픽스처 (STRATEGY/STRATEGY_CYCLE은 INFINITE 전용이므로 별도 생성)
        Strategy vrStrat = aStrategy().accountId(ACCOUNT.id()).type(StrategyType.VR).build();
        UUID vrVersionId = UUID.randomUUID();
        StrategyCycle vrCycle = aStrategyCycle()
                .strategyId(vrStrat.id())
                .strategyVersionId(vrVersionId)
                .startAmount(new BigDecimal("5000.00"))
                .startDate(LocalDate.now(FIXED).minusDays(1))
                .build();
        // VR 잔고 이력 — holdings=5, deposit=$5000 (live 잔고 검증 통과용)
        CyclePosition vrHistory = aCyclePosition()
                .id(null)
                .strategyCycleId(vrCycle.id())
                .deposit(new BigDecimal("5000.00"))
                .closingPrice(new BigDecimal("22.00"))
                .avgPrice(new BigDecimal("20.00"))
                .holdings(BigDecimal.valueOf(5))
                .build();
        CyclePosition vrOpening = CyclePosition.cycleStartSnapshot(
                vrCycle.id(), new BigDecimal("5000.00"), new BigDecimal("22.00"));

        // VR 사이클·버전 상세 — CycleOrderComputer에서 VrInput 조립 시 조회됨
        StrategyCycleVrDetail cycleVr = new StrategyCycleVrDetail(
                vrCycle.id(), new BigDecimal("1000.00"), 10, new BigDecimal("2500.00"), 0L);
        StrategyVrDetail vrDetail = new StrategyVrDetail(vrVersionId, 4, new BigDecimal("15.00"), 0,
                10, 52, 26, 10, new BigDecimal("0.75"), 52, 26, new BigDecimal("0.75"));

        // VR buildOrders 결과: LIMIT + AT_OPEN 주문만 반환 (매수 1주 + 매도 1주)
        Order vrBuyTemplate = template().orderType(OrderType.LIMIT).timing(OrderTiming.AT_OPEN)
                .price(new BigDecimal("22.00")).build().withLeg("TEST_VR_BUY");
        Order vrSellTemplate = template().orderType(OrderType.LIMIT).timing(OrderTiming.AT_OPEN).direction(OrderDirection.SELL)
                .price(new BigDecimal("25.00")).build().withLeg("TEST_VR_SELL");
        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        // 잔고: VR도 cycle_position DB 이력에서 로드 (TradingBalanceLoader.loadPositionOrThrow)
        givenLedger(vrStrat, vrHistory);
        when(cyclePositionStore.findFirstOne(vrCycle.id())).thenReturn(Optional.of(vrOpening));
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(vrCycle.id()), any())).thenReturn(List.of());
        // VR 전용 포트 — CycleOrderComputer가 VrInput 조립 시 호출
        when(strategyCycleStore.findVrDetail(vrCycle.id())).thenReturn(Optional.of(cycleVr));
        when(strategyStore.findVrDetail(vrVersionId)).thenReturn(Optional.of(vrDetail));
        when(orderStore.sumFilledBuyAmountByCycleId(vrCycle.id())).thenReturn(BigDecimal.ZERO);
        // buildOrders: VR 전략은 LIMIT + AT_OPEN 주문만 반환
        when(vrStrategy.buildOrders(any(VrPosition.class), eq(StrategyTicker.SOXL), any(), any()))
                .thenReturn(List.of(vrBuyTemplate.toPlanned(), vrSellTemplate.toPlanned()));
        // 당일 AT_CLOSE 생성 주문 0건(AT_OPEN만 존재)이어도 마감 리포트까지 도달해야 함 — 아래 rollIfDue 검증 대상
        lenient().when(tossExecutionPort.getExecutions(any(), any(), eq(StrategyTicker.SOXL), eq(ACCOUNT_REF))).thenReturn(List.of());
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);

        placeAndReport(List.of(new BatchContext(vrStrat, vrCycle, ACCOUNT, USER)), TODAY);

        // VR 전용 포트 호출 검증 — CycleOrderComputer가 VrInput를 올바르게 조립했음을 확인
        verify(strategyCycleStore).findVrDetail(vrCycle.id());
        verify(strategyStore).findVrDetail(vrVersionId);
        verify(orderStore).sumFilledBuyAmountByCycleId(vrCycle.id());
        verify(orderStore, never()).saveAll(argThat(saved ->
                saved.stream().anyMatch(order -> order.timing() == OrderTiming.AT_OPEN)));
        verify(brokerOrderPort, never()).place(any(), any());
        // VR only 배치 — PRIVACY 기준매매표 조회가 발생하지 않아야 함
        verify(privacyTradePort, never()).findTodayTrade(any());
        // 당일 생성 가능한 AT_CLOSE 주문이 0건이어도 마감 리포트(saveCyclePosition→rollIfDue)까지는 실행돼야 한다
        // (예수금 부족으로 사다리를 못 만드는 날에도 롤오버 판정이 매일 돌아야 영구 데드락에 빠지지 않음)
        verify(cyclePositionStore).save(any());
        verify(vrRolloverService).rollIfDue(any(), any(), any());
    }

    private TradingAccount account(String accountId) {
        UUID id = UUID.fromString(accountId);
        return TradingFixtures.tradingAccount(id, UUID.nameUUIDFromBytes(("user-" + accountId).getBytes()));
    }

    private Strategy strategy(TradingAccount account) {
        return aStrategy().accountId(account.id()).build();
    }

    private Order plannedBuy(TradingAccount account, StrategyCycle cycle, String price) {
        return anOrder()
                .accountId(account.id())
                .strategyCycleId(cycle.id())
                .tradeDate(LocalDate.now(FIXED))
                .orderType(OrderType.LIMIT)
                .quantity(BigDecimal.valueOf(1))
                .price(new BigDecimal(price))
                .build();
    }

    private Order placedOrder(TradingAccount account, StrategyCycle cycle) {
        return anOrder()
                .accountId(account.id())
                .strategyCycleId(cycle.id())
                .tradeDate(LocalDate.now(FIXED))
                .orderType(OrderType.LIMIT)
                .direction(OrderDirection.SELL)
                .quantity(BigDecimal.valueOf(1))
                .price(new BigDecimal("25.00"))
                .status(OrderStatus.PLACED)
                .externalOrderId("ORD-EXISTING")
                .build();
    }

    private Order buyTemplate(StrategyTicker ticker, String amount, OrderTiming timing) {
        return template().ticker(ticker).orderType(OrderType.LIMIT).timing(timing).price(new BigDecimal(amount)).build()
                .withLeg("TEST_" + ticker + "_" + timing + "_BUY_" + amount.replace(".", "_"));
    }

    // ── filterScheduledStart 경계 테스트 (executeBatch/placeOpen 공통) ───────

    @Test
    void executeBatch_scheduledStartEqualsTradeDate_skipsCycleWithoutProcessing() throws InterruptedException {
        // 경계값 — startDate == tradeDate(오늘) → tradeDate.isAfter(startDate)=false → skip
        LocalDate today = LocalDate.now(FIXED);
        StrategyCycle scheduledCycle = aStrategyCycle()
                .strategyId(STRATEGY.id())
                .strategyVersionId(STRATEGY_VERSION_ID)
                .startAmount(new BigDecimal("1000.00"))
                .startDate(today)
                .build();

        givenMarketOpen();

        service.placeClose(List.of(new BatchContext(STRATEGY, scheduledCycle, ACCOUNT, USER)), TODAY);

        // 시작예정일 미도래 — 잔고 조회조차 진입하지 않는다 (필터에서 조기 제외)
        verify(cyclePositionStore, never()).findLatestOneByStrategyId(any());
        verify(orderStore, never()).saveAll(any());
        verify(brokerOrderPort, never()).place(any(), any());
    }

    @Test
    void executeBatch_scheduledStartAfterTradeDate_skipsCycleWithoutProcessing() throws InterruptedException {
        // startDate > tradeDate(오늘) → 아직 미도래 → skip (경계값과 동일 분기, 요구사항 완전성 검증용)
        LocalDate today = LocalDate.now(FIXED);
        StrategyCycle futureCycle = aStrategyCycle()
                .strategyId(STRATEGY.id())
                .strategyVersionId(STRATEGY_VERSION_ID)
                .startAmount(new BigDecimal("1000.00"))
                .startDate(today.plusDays(5))
                .build();

        givenMarketOpen();

        service.placeClose(List.of(new BatchContext(STRATEGY, futureCycle, ACCOUNT, USER)), TODAY);

        verify(cyclePositionStore, never()).findLatestOneByStrategyId(any());
        verify(orderStore, never()).saveAll(any());
        verify(brokerOrderPort, never()).place(any(), any());
    }

    @Test
    void executeBatch_scheduledStartBeforeTradeDate_executesNormally() throws InterruptedException {
        // startDate < tradeDate(오늘) → 정상 실행 (경계값 바로 다음날)
        LocalDate today = LocalDate.now(FIXED);
        StrategyCycle startedCycle = aStrategyCycle()
                .strategyId(STRATEGY.id())
                .strategyVersionId(STRATEGY_VERSION_ID)
                .startAmount(new BigDecimal("1000.00"))
                .startDate(today.minusDays(1))
                .build();
        Order template = buyTemplate(StrategyTicker.SOXL, "20.00", OrderTiming.AT_CLOSE);

        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        givenLedger(STRATEGY, NORMAL_HISTORY);
        givenInfinitePlan(template);
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(startedCycle.id()), any())).thenReturn(List.of());
        givenNoExecutions();

        service.placeClose(List.of(new BatchContext(STRATEGY, startedCycle, ACCOUNT, USER)), TODAY);

        // 필터를 통과해 잔고 조회·계획 저장까지 진행된다
        verify(cyclePositionStore).findLatestOneByStrategyId(STRATEGY.id());
        verify(orderStore).saveAll(anyList());
    }

    @Test
    void placeOpen_scheduledStartEqualsTradeDate_skipsCycleWithoutProcessing() throws InterruptedException {
        // 개장 스케쥴러가 넘기는 거래일(OPEN_TRADE_DATE)을 그대로 경계로 사용
        // (월 22:30 발화 시 tradeDate=화, 화 22:30 발화 시 tradeDate=수 — 어느 시각에 실행되든 boundary는 동일 규칙)
        LocalDate tradeDate = OPEN_TRADE_DATE;
        StrategyCycle scheduledCycle = aStrategyCycle()
                .strategyId(STRATEGY.id())
                .strategyVersionId(STRATEGY_VERSION_ID)
                .startAmount(new BigDecimal("1000.00"))
                .startDate(tradeDate)
                .build();

        givenMarketOpen();

        service.placeOpen(List.of(new BatchContext(STRATEGY, scheduledCycle, ACCOUNT, USER)), OPEN_TRADE_DATE);

        verify(cyclePositionStore, never()).findLatestOneByStrategyId(any());
        verify(orderStore, never()).saveAll(any());
        verify(orderStore, never()).findAtOpenPlannedByCycleAndDate(any(), any());
    }

    @Test
    void placeOpen_scheduledStartBeforeTradeDate_executesNormally() throws InterruptedException {
        // startDate가 다음 거래일 하루 전 — 정상적으로 개장 order 생성까지 진행
        LocalDate tradeDate = OPEN_TRADE_DATE;
        StrategyCycle startedCycle = aStrategyCycle()
                .strategyId(STRATEGY.id())
                .strategyVersionId(STRATEGY_VERSION_ID)
                .startAmount(new BigDecimal("1000.00"))
                .startDate(tradeDate.minusDays(1))
                .build();
        // AT_CLOSE는 이제 개장 스케쥴러에서 생성되지 않음(close 전담) — AT_OPEN으로 생성 확인
        Order template = buyTemplate(StrategyTicker.SOXL, "20.00", OrderTiming.AT_OPEN);

        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        givenLedger(STRATEGY, NORMAL_HISTORY);
        givenInfinitePlan(template);

        service.placeOpen(List.of(new BatchContext(STRATEGY, startedCycle, ACCOUNT, USER)), OPEN_TRADE_DATE);

        verify(cyclePositionStore).findLatestOneByStrategyId(STRATEGY.id());
        verify(orderStore).saveAll(anyList());
    }

    // --- 재기동 재개: 단계 체크포인트·종료 인터럽트·리포트 재개 ---

    // 기존 PLANNED 주문이 있는 정상 흐름 stub — 계획 skip 후 접수·리포트까지 진행
    private void stubExistingPlannedFlow() {
        Order alreadyPlanned = savedOrder(STRATEGY_CYCLE).price(PRICE).build();
        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        givenMarketOpen();
        givenLedger(STRATEGY, NORMAL_HISTORY);
        when(orderStore.findPlannedOrPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any())).thenReturn(List.of(alreadyPlanned));
        when(orderStore.findPlannedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any())).thenReturn(List.of(alreadyPlanned));
        lenient().when(orderStore.findPlacedByCycleAndDate(eq(STRATEGY_CYCLE.id()), any())).thenReturn(List.of());
        when(brokerOrderPort.place(any(), eq(ACCOUNT_REF))).thenReturn(brokerResult("ORD-001"));
        givenNoExecutions();
    }

    @Test
    void executeBatch_normalFlow_recordsPhasesInOrder() throws InterruptedException {
        stubExistingPlannedFlow();

        placeAndReportSubmitted(List.of(CONTEXT), TODAY);

        LocalDate today = LocalDate.now(FIXED);
        InOrder inOrder = inOrder(batchRunStore, brokerOrderPort, tossExecutionPort);
        inOrder.verify(batchRunStore).recordPhase(TradingBatchJob.CLOSE, today, TradingBatchPhase.STARTED);
        inOrder.verify(batchRunStore).recordPhase(TradingBatchJob.CLOSE, today, TradingBatchPhase.PLACING);
        inOrder.verify(brokerOrderPort).place(any(), eq(ACCOUNT_REF));
        inOrder.verify(batchRunStore).recordPhase(TradingBatchJob.CLOSE, today, TradingBatchPhase.PLACED);
        inOrder.verify(tossExecutionPort).getExecutions(any(), any(), any(), eq(ACCOUNT_REF));
        inOrder.verify(batchRunStore).recordPhase(TradingBatchJob.CLOSE, today, TradingBatchPhase.DONE);
    }

    @Test
    void executeBatch_holiday_recordsDone() throws InterruptedException {
        when(marketCalendarPort.isMarketOpen(any())).thenReturn(false);

        service.placeClose(List.of(CONTEXT), TODAY);

        // 시작 기록이 이전 관리자 수동 실행(runNow)의 DONE을 덮어써야 중단 시 재개 판정이 가려지지 않는다
        InOrder inOrder = inOrder(batchRunStore);
        inOrder.verify(batchRunStore).recordPhase(TradingBatchJob.CLOSE, LocalDate.now(FIXED), TradingBatchPhase.STARTED);
        inOrder.verify(batchRunStore).recordPhase(TradingBatchJob.CLOSE, LocalDate.now(FIXED), TradingBatchPhase.DONE);
        verify(batchRunStore, never()).recordPhase(any(), any(), eq(TradingBatchPhase.PLACING));
    }

    @Test
    void placeOpen_holiday_recordsStartedThenDone() throws InterruptedException {
        when(marketCalendarPort.isMarketOpen(any())).thenReturn(false);

        service.placeOpen(List.of(CONTEXT), OPEN_TRADE_DATE);

        LocalDate tradeDate = OPEN_TRADE_DATE;
        InOrder inOrder = inOrder(batchRunStore);
        inOrder.verify(batchRunStore).recordPhase(TradingBatchJob.OPEN, tradeDate, TradingBatchPhase.STARTED);
        inOrder.verify(batchRunStore).recordPhase(TradingBatchJob.OPEN, tradeDate, TradingBatchPhase.DONE);
    }

    @Test
    void resumeCloseReport_skipsReportedStrategy_reportsOthers_recordsDone() throws InterruptedException {
        LocalDate today = LocalDate.now(FIXED);
        // 두 번째 전략 — 같은 계좌·종목, 리포트 미완료
        Strategy pendingStrategy = aStrategy().accountId(ACCOUNT.id()).build();
        StrategyCycle pendingCycle = aStrategyCycle()
                .strategyId(pendingStrategy.id())
                .strategyVersionId(STRATEGY_VERSION_ID)
                .startAmount(new BigDecimal("1000.00"))
                .startDate(LocalDate.now(FIXED).minusDays(1))
                .build();
        // 세 번째 전략 — 당일 주문 없는 PRIVACY(기준 미수신·장중 신규 등)는 리포트 대상 아님
        Strategy idleStrategy = aStrategy().accountId(ACCOUNT.id()).type(StrategyType.PRIVACY).build();
        StrategyCycle idleCycle = aStrategyCycle()
                .strategyId(idleStrategy.id())
                .strategyVersionId(STRATEGY_VERSION_ID)
                .startAmount(new BigDecimal("1000.00"))
                .startDate(LocalDate.now(FIXED).minusDays(1))
                .build();
        BatchContext reported = CONTEXT;
        BatchContext pending = new BatchContext(pendingStrategy, pendingCycle, ACCOUNT, USER);
        BatchContext idle = new BatchContext(idleStrategy, idleCycle, ACCOUNT, USER);
        when(batchRunStore.isReported(today, STRATEGY.id())).thenReturn(true);
        Order pendingOrder = anOrder()
                .accountId(ACCOUNT.id())
                .strategyCycleId(pendingCycle.id())
                .tradeDate(today)
                .orderLeg("BUY_LOC")
                .quantity(BigDecimal.valueOf(1))
                .price(PRICE)
                .status(OrderStatus.PLACED)
                .externalOrderId("ORD-9")
                .build();
        when(orderStore.findCurrentLedgerOrders(pendingStrategy.id(), today)).thenReturn(List.of(pendingOrder));
        when(orderStore.findCurrentLedgerOrders(idleStrategy.id(), today)).thenReturn(List.of());
        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        when(cyclePositionStore.findLatestOneByStrategyId(pendingStrategy.id())).thenReturn(Optional.of(aCyclePosition()
                .id(null)
                .strategyCycleId(pendingCycle.id())
                .deposit(new BigDecimal("1000.00"))
                .closingPrice(new BigDecimal("22.00"))
                .avgPrice(new BigDecimal("20.00"))
                .holdings(BigDecimal.valueOf(10))
                .build()));
        givenNoExecutions();

        service.reportClose(List.of(reported, pending, idle), TODAY, false, true);

        verify(orderStore).markCancelled(pendingOrder.id()); // 당일 접수 주문이 리포트 입력으로 재구성됨

        verify(tossExecutionPort, times(1)).getExecutions(any(), any(), any(), eq(ACCOUNT_REF)); // pending 1건만
        verify(cyclePositionStore).save(argThat(p -> p.strategyCycleId().equals(pendingCycle.id())));
        verify(cyclePositionStore, never()).save(argThat(p -> p.strategyCycleId().equals(STRATEGY_CYCLE.id())));
        verify(cyclePositionStore, never()).findLatestOneByStrategyId(STRATEGY.id());
        verify(cyclePositionStore, never()).save(argThat(p -> p.strategyCycleId().equals(idleCycle.id())));
        verify(batchRunStore).recordPhase(TradingBatchJob.CLOSE, today, TradingBatchPhase.DONE);
    }

    // --- 확정 종가 없음 → 마감 리포트 보류 ---

    private static final Strategy TQQQ_STRATEGY = aStrategy()
            .accountId(ACCOUNT.id())
            .ticker(StrategyTicker.TQQQ)
            .build();
    private static final StrategyCycle TQQQ_CYCLE = aStrategyCycle()
            .strategyId(TQQQ_STRATEGY.id())
            .strategyVersionId(STRATEGY_VERSION_ID)
            .startAmount(new BigDecimal("1000.00"))
            .startDate(LocalDate.now(FIXED).minusDays(1))
            .build();
    private static final String DEFER_ALERT = "[마감 리포트 보류] [TQQQ] 확정 종가 없음 — 매시 정각 5분에 리포트를 다시 시도합니다";

    // 전략 하나의 체결 조회가 실패하면 DONE을 남기지 않아 매시 재시도가 그 전략만 이어받는다. 사용자 알림은 첫(예약) 실행에서만
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void 체결_조회가_실패한_전략이_있으면_DONE을_남기지_않고_재시도는_관리자에게만_알린다(boolean scheduled) throws InterruptedException {
        LocalDate today = LocalDate.now(FIXED);
        stubSoxlReportTarget(today);
        when(tossExecutionPort.getExecutions(any(), any(), any(), any())).thenThrow(new StubBrokerApiException("503"));
        doReturn(CancelOutcome.CANCELLED).when(brokerOrderPort).cancel(any(), any());

        service.reportClose(List.of(CONTEXT), TODAY, scheduled, !scheduled);

        verify(batchRunStore, never()).markReported(any(), any());
        verify(batchRunStore, never()).recordPhase(any(), any(), eq(TradingBatchPhase.DONE));
        verify(eventPublisher).publishEvent(any(TradingErrorEvent.class));
        verify(eventPublisher, times(scheduled ? 1 : 0)).publishEvent(argThat((Object e) -> e instanceof TradingProblemEvent t && USER.userId().equals(t.userId())));
    }

    // 접수가 끝나지 않은 날 — 접수된 주문이 있는 전략만 리포트하고, 계획만 됐거나 주문이 없는 전략의 상태는 넘기지 않는다
    @Test
    void 접수가_끝나지_않은_날은_접수된_주문이_있는_전략만_리포트한다() throws InterruptedException {
        LocalDate today = LocalDate.now(FIXED);
        when(batchRunStore.findPhase(TradingBatchJob.CLOSE, today)).thenReturn(Optional.of(TradingBatchPhase.PLACING));
        stubSoxlReportTarget(today);
        when(orderStore.findCurrentLedgerOrders(TQQQ_STRATEGY.id(), today)).thenReturn(List.of(anOrder()
                .accountId(ACCOUNT.id()).strategyCycleId(TQQQ_CYCLE.id()).tradeDate(today).status(OrderStatus.PLANNED).build()));

        service.reportClose(List.of(CONTEXT,
                new BatchContext(TQQQ_STRATEGY, TQQQ_CYCLE, ACCOUNT, USER)), TODAY, true, false);

        verify(batchRunStore).markReported(today, STRATEGY.id());
        verify(batchRunStore, never()).markReported(today, TQQQ_STRATEGY.id());
        verify(batchRunStore).recordPhase(TradingBatchJob.CLOSE, today, TradingBatchPhase.DONE);
    }

    // 접수 도중 끊겨 결과를 모르는 주문만 남은 전략 — DONE을 남기면 관리자가 정정해도 리포트가 다시 돌지 않는다
    @Test
    void 접수가_끝나지_않은_날_결과_불명_주문만_남은_전략이_있으면_DONE을_남기지_않는다() throws InterruptedException {
        LocalDate today = LocalDate.now(FIXED);
        when(batchRunStore.findPhase(TradingBatchJob.CLOSE, today)).thenReturn(Optional.of(TradingBatchPhase.PLACING));
        when(orderStore.findCurrentLedgerOrders(STRATEGY.id(), today)).thenReturn(List.of(anOrder()
                .accountId(ACCOUNT.id()).strategyCycleId(STRATEGY_CYCLE.id()).tradeDate(today).orderLeg("BUY_LOC")
                .status(OrderStatus.SUBMITTING).build()));

        service.reportClose(List.of(CONTEXT), TODAY, true, false);

        verify(batchRunStore, never()).recordPhase(any(), any(), any());
        verify(eventPublisher).publishEvent(argThat((Object e) -> e instanceof TradingErrorEvent t
                && t.message().startsWith("[접수 결과 불명 — 리포트 대기]")));
    }

    // SOXL 전략을 접수 주문 1건이 있는 리포트 대상으로 만든다
    private void stubSoxlReportTarget(LocalDate today) {
        when(orderStore.findCurrentLedgerOrders(STRATEGY.id(), today)).thenReturn(List.of(anOrder()
                .accountId(ACCOUNT.id()).strategyCycleId(STRATEGY_CYCLE.id()).tradeDate(today).orderLeg("BUY_LOC")
                .quantity(BigDecimal.ONE).price(PRICE).status(OrderStatus.PLACED).externalOrderId("ORD-S").build()));
        givenLedger(STRATEGY, NORMAL_HISTORY);
        when(marketData.confirmedBars(anyCollection(), any(LocalDate.class))).thenReturn(bars(Map.of(StrategyTicker.SOXL, PRICE)));
    }

    // 첫(예약) 리포트에서 확정 종가가 빠지면 그 종목만 보류하고 반환한다 — 알림·DONE 없이 스케줄러가 재조회를 예약한다
    @Test
    void 확정_종가가_없는_종목의_전략은_리포트하지_않고_알림도_DONE도_남기지_않는다() throws InterruptedException {
        LocalDate today = LocalDate.now(FIXED);
        List<BatchContext> contexts = stubResumeWithTqqqPending();
        when(batchRunStore.isReported(today, STRATEGY.id())).thenReturn(false, false, true); // 대상 선정과 원장 저장 때는 미리포트, 마무리 때는 완료
        // SOXL(STRATEGY)도 리포트 대상으로 만든다 — 종가는 SOXL만 있고 TQQQ 확정 봉 없음
        when(orderStore.findCurrentLedgerOrders(STRATEGY.id(), today)).thenReturn(List.of(anOrder()
                .accountId(ACCOUNT.id())
                .strategyCycleId(STRATEGY_CYCLE.id())
                .tradeDate(today)
                .orderLeg("BUY_LOC")
                .quantity(BigDecimal.valueOf(1))
                .price(PRICE)
                .status(OrderStatus.PLACED)
                .externalOrderId("ORD-S")
                .build()));
        givenLedger(STRATEGY, NORMAL_HISTORY);
        when(marketData.confirmedBars(anyCollection(), any(LocalDate.class))).thenReturn(bars(Map.of(StrategyTicker.SOXL, PRICE)));

        Set<StrategyTicker> deferred = service.reportClose(contexts, TODAY, false, false);

        assertThat(deferred).containsExactly(StrategyTicker.TQQQ);
        verify(batchRunStore).markReported(today, STRATEGY.id());
        verify(batchRunStore, never()).markReported(today, TQQQ_STRATEGY.id());
        verify(cyclePositionStore, never()).save(argThat(p -> p.strategyCycleId().equals(TQQQ_CYCLE.id())));
        verify(batchRunStore, never()).recordPhase(any(), any(), eq(TradingBatchPhase.DONE));
        // 종가는 대상 전 종목을 한 번에 조회하고 재조회 대기는 없다(재조회는 스케줄러 몫)
        verify(marketData, times(1)).confirmedBars(anyCollection(), any(LocalDate.class));
        verify(eventPublisher, never()).publishEvent(argThat((Object e) -> e instanceof TradingErrorEvent t
                && t.message().startsWith("[마감 리포트 보류]")));
    }

    // 리포트 재개 공통 — SOXL(STRATEGY)은 이미 리포트, TQQQ는 미리포트·당일 접수 주문 보유
    private List<BatchContext> stubResumeWithTqqqPending() {
        LocalDate today = LocalDate.now(FIXED);
        when(batchRunStore.isReported(today, STRATEGY.id())).thenReturn(true);
        Order tqqqPlaced = anOrder()
                .accountId(ACCOUNT.id())
                .strategyCycleId(TQQQ_CYCLE.id())
                .tradeDate(today)
                .ticker(StrategyTicker.TQQQ)
                .orderLeg("BUY_LOC")
                .quantity(BigDecimal.valueOf(1))
                .price(PRICE)
                .status(OrderStatus.PLACED)
                .externalOrderId("ORD-T")
                .build();
        when(orderStore.findCurrentLedgerOrders(TQQQ_STRATEGY.id(), today)).thenReturn(List.of(tqqqPlaced));
        lenient().when(cyclePositionStore.findLatestOneByStrategyId(TQQQ_STRATEGY.id())).thenReturn(Optional.of(positionOf(TQQQ_CYCLE, "1000.00", PRICE)));
        givenNoExecutions();
        return List.of(CONTEXT,
                new BatchContext(TQQQ_STRATEGY, TQQQ_CYCLE, ACCOUNT, USER));
    }

    @Test
    void 보류된_전략은_리포트_재개에서_그_전략만_리포트한다() throws InterruptedException {
        LocalDate today = LocalDate.now(FIXED);
        List<BatchContext> contexts = stubResumeWithTqqqPending();
        givenConfirmedClose(StrategyTicker.TQQQ, PRICE);

        service.reportClose(contexts, TODAY, false, true);

        verify(batchRunStore).markReported(today, TQQQ_STRATEGY.id());
        verify(batchRunStore, never()).markReported(today, STRATEGY.id());
        verify(cyclePositionStore, never()).save(argThat(p -> p.strategyCycleId().equals(STRATEGY_CYCLE.id())));
        verify(batchRunStore).recordPhase(TradingBatchJob.CLOSE, today, TradingBatchPhase.DONE);
    }

    // 조회 자체가 실패하면(인증 실패·장애) "종가 없음"이 아니라 원인을 알림에 적는다 — 기다려도 풀리지 않는 실패를 가린다
    @Test
    void 확정_종가_조회가_실패하면_보류_알림에_원인을_적는다() throws InterruptedException {
        List<BatchContext> contexts = stubResumeWithTqqqPending();
        when(marketData.confirmedBars(anyCollection(), any(LocalDate.class)))
                .thenThrow(new MarketDataApiException("시세 조회에 실패했습니다.", new IllegalStateException("403 Forbidden")));

        Set<StrategyTicker> deferred = service.reportClose(contexts, TODAY, false, true);

        assertThat(deferred).containsExactly(StrategyTicker.TQQQ);
        verify(batchRunStore, never()).recordPhase(any(), any(), eq(TradingBatchPhase.DONE));
        verify(eventPublisher).publishEvent(new TradingErrorEvent(
                "[마감 리포트 보류] [TQQQ] 확정 종가 조회 실패: 시세 조회에 실패했습니다. (403 Forbidden) — 매시 정각 5분에 리포트를 다시 시도합니다"));
    }

    @Test
    void 리포트_재개에서도_종가가_없으면_DONE을_남기지_않는다() throws InterruptedException {
        LocalDate today = LocalDate.now(FIXED);
        List<BatchContext> contexts = stubResumeWithTqqqPending();
        lenient().when(marketData.confirmedBars(anyCollection(), any(LocalDate.class))).thenReturn(Map.of());

        service.reportClose(contexts, TODAY, false, true);

        verify(batchRunStore, never()).markReported(any(), any());
        verify(cyclePositionStore, never()).save(any());
        verify(batchRunStore, never()).recordPhase(any(), any(), eq(TradingBatchPhase.DONE));
        // 재개 경로는 재조회 없이 1회
        verify(marketData, times(1)).confirmedBars(anyCollection(), any(LocalDate.class));
        verify(eventPublisher).publishEvent(new TradingErrorEvent(DEFER_ALERT));
    }

    // 계획 시점 잔고(X)가 아니라 리포트 시점 최신 포지션(Y, 사이에 append된 투자금 추가·수동 보정)이 스냅샷 기준이어야 한다
    @Test
    void report_usesLatestPositionAtReportTime_notPlanTimeBalance() throws InterruptedException {
        LocalDate today = LocalDate.now(FIXED);
        Order placed = anOrder()
                .accountId(ACCOUNT.id())
                .strategyCycleId(STRATEGY_CYCLE.id())
                .tradeDate(today)
                .orderLeg("BUY_LOC")
                .quantity(BigDecimal.valueOf(1))
                .price(PRICE)
                .status(OrderStatus.PLACED)
                .externalOrderId("ORD-1")
                .build();
        when(orderStore.findCurrentLedgerOrders(STRATEGY.id(), today)).thenReturn(List.of(placed));
        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        // X: 계획 시점 잔고(balanceLoader 경유)
        givenLedger(STRATEGY, positionOf(STRATEGY_CYCLE, "1000.00", PRICE));
        // Y: 리포트 시점 최신 포지션
        when(cyclePositionStore.findLatestOne(STRATEGY_CYCLE.id())).thenReturn(Optional.of(aCyclePosition()
                .strategyCycleId(STRATEGY_CYCLE.id())
                .deposit(new BigDecimal("1777.00"))
                .closingPrice(PRICE)
                .avgPrice(PRICE)
                .holdings(BigDecimal.valueOf(15))
                .build()));
        lenient().when(tossExecutionPort.getExecutions(any(), any(), any(), eq(ACCOUNT_REF))).thenReturn(List.of(
                new Execution(today, StrategyTicker.SOXL, OrderDirection.BUY, 1, PRICE, PRICE, "ORD-1")));

        service.reportClose(List.of(CONTEXT), TODAY, false, true);

        // Y(15주, 1777.00)에 이 체결(BUY 1주 × PRICE)이 얹힌다 — X(10주, 1000.00) 기준이 아님
        verify(cyclePositionStore).save(argThat(p -> p.holdings().compareTo(BigDecimal.valueOf(16)) == 0
                && p.deposit().compareTo(new BigDecimal("1777.00").subtract(PRICE)) == 0));
    }

    @Test
    void resumeCloseReport_includesAlreadyFilledOrders_soFillsAreNotLost() throws InterruptedException {
        LocalDate today = LocalDate.now(FIXED);
        // 체결 상태 기록 후 포지션 저장 전에 중단 — 주문은 이미 FILLED라 PLACED 조회로는 빠진다
        Order filled = anOrder()
                .accountId(ACCOUNT.id())
                .strategyCycleId(STRATEGY_CYCLE.id())
                .tradeDate(today)
                .orderLeg("BUY_LOC")
                .quantity(BigDecimal.valueOf(2))
                .price(PRICE)
                .status(OrderStatus.FILLED)
                .externalOrderId("ORD-F")
                .build();
        Order failed = anOrder()
                .accountId(ACCOUNT.id())
                .strategyCycleId(STRATEGY_CYCLE.id())
                .tradeDate(today)
                .quantity(BigDecimal.valueOf(1))
                .price(PRICE)
                .status(OrderStatus.FAILED)
                .build();
        when(orderStore.findCurrentLedgerOrders(STRATEGY.id(), today)).thenReturn(List.of(filled, failed));
        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        givenLedger(STRATEGY, positionOf(STRATEGY_CYCLE, "1000.00", PRICE));
        lenient().when(tossExecutionPort.getExecutions(any(), any(), any(), eq(ACCOUNT_REF))).thenReturn(List.of(
                new Execution(today, StrategyTicker.SOXL, OrderDirection.BUY, 2, PRICE, PRICE.multiply(BigDecimal.TWO), "ORD-F")));

        service.reportClose(List.of(CONTEXT), TODAY, false, true);

        verify(orderStore).markFilled(filled.id(), BigDecimal.valueOf(2), PRICE.setScale(2), OrderStatus.FILLED);
        verify(orderStore, never()).markCancelled(failed.id()); // 접수 안 된(externalOrderId 없음) 주문은 제외
    }

    @Test
    void resumeCloseReport_excludesManualCorrectionOrders_fromOwnOrders() throws InterruptedException {
        LocalDate today = LocalDate.now(FIXED);
        Order own = anOrder()
                .accountId(ACCOUNT.id())
                .strategyCycleId(STRATEGY_CYCLE.id())
                .tradeDate(today)
                .orderLeg("BUY_LOC")
                .quantity(BigDecimal.valueOf(2))
                .price(PRICE)
                .status(OrderStatus.FILLED)
                .externalOrderId("ORD-OWN")
                .filledQuantity(BigDecimal.valueOf(2))
                .filledPrice(PRICE)
                .build();
        // 수동 체결 보정 행 — 포지션을 이미 직접 기록했으므로 재개 리포트가 다시 더하면 안 된다
        Order manual = Order.filledManual(ACCOUNT.id(), STRATEGY_CYCLE.id(), today, StrategyTicker.SOXL,
                OrderTiming.AT_CLOSE, OrderDirection.BUY, BigDecimal.valueOf(3), PRICE, "ORD-MANUAL");
        Order manualWithId = anOrder()
                .accountId(manual.accountId())
                .strategyCycleId(manual.strategyCycleId())
                .tradeDate(manual.tradeDate())
                .ticker(manual.ticker())
                .orderType(manual.orderType())
                .timing(manual.timing())
                .direction(manual.direction())
                .orderLeg(manual.orderLeg())
                .quantity(manual.quantity())
                .price(manual.price())
                .status(manual.status())
                .externalOrderId(manual.externalOrderId())
                .filledQuantity(manual.filledQuantity())
                .filledPrice(manual.filledPrice())
                .build();
        when(orderStore.findCurrentLedgerOrders(STRATEGY.id(), today)).thenReturn(List.of(own, manualWithId));
        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        givenLedger(STRATEGY, positionOf(STRATEGY_CYCLE, "1000.00", PRICE));
        lenient().when(tossExecutionPort.getExecutions(any(), any(), any(), eq(ACCOUNT_REF))).thenReturn(List.of(
                new Execution(today, StrategyTicker.SOXL, OrderDirection.BUY, 2, PRICE, PRICE.multiply(BigDecimal.TWO), "ORD-OWN"),
                new Execution(today, StrategyTicker.SOXL, OrderDirection.BUY, 3, PRICE, PRICE.multiply(BigDecimal.valueOf(3)), "ORD-MANUAL")));

        service.reportClose(List.of(CONTEXT), TODAY, false, true);

        verify(orderStore).markFilled(eq(own.id()), any(), any(), eq(OrderStatus.FILLED));
        verify(orderStore, never()).markFilled(eq(manualWithId.id()), any(), any(), any());
    }

    @Test
    void resumeCloseReport_includesVrWithoutOrders_soRolloverIsChecked() throws InterruptedException {
        LocalDate today = LocalDate.now(FIXED);
        // VR 전략 — 당일 주문 0건이어도 일반 마감 경로(planAll)처럼 리포트까지 흘러 rollIfDue가 매일 판정돼야 한다
        Strategy vr = aStrategy().accountId(ACCOUNT.id()).type(StrategyType.VR).ticker(StrategyTicker.TQQQ).build();
        StrategyCycle vrCycle = aStrategyCycle()
                .strategyId(vr.id())
                .strategyVersionId(STRATEGY_VERSION_ID)
                .startAmount(new BigDecimal("1000.00"))
                .startDate(LocalDate.now(FIXED).minusDays(1))
                .build();
        givenStartPrice(StrategyTicker.TQQQ, PRICE, PRICE);
        givenConfirmedClose(StrategyTicker.TQQQ, PRICE);
        givenLedger(vr, positionOf(vrCycle, "1000.00", PRICE));
        givenNoExecutions();

        service.reportClose(List.of(new BatchContext(vr, vrCycle, ACCOUNT, USER)), TODAY, false, true);

        verify(vrRolloverService).rollIfDue(any(), any(), eq(today));
    }

    @Test
    void resumeCloseReport_includesInfiniteWithoutOrders_soReverseModeAdvances() throws InterruptedException {
        LocalDate today = LocalDate.now(FIXED);
        // 리버스에서 보유 < 분할수/2면 주문이 0건이다 — 리포트가 돌지 않으면 첫날 판정이 매일 반복돼 영구히 멈춘다
        Strategy infinite = aStrategy().accountId(ACCOUNT.id()).type(StrategyType.INFINITE).ticker(StrategyTicker.TQQQ).build();
        StrategyCycle cycle = aStrategyCycle()
                .strategyId(infinite.id())
                .strategyVersionId(STRATEGY_VERSION_ID)
                .startAmount(new BigDecimal("1000.00"))
                .startDate(LocalDate.now(FIXED).minusDays(1))
                .build();
        givenStartPrice(StrategyTicker.TQQQ, PRICE, PRICE);
        givenConfirmedClose(StrategyTicker.TQQQ, PRICE);
        givenLedger(infinite, positionOf(cycle, "1000.00", PRICE));
        givenNoExecutions();

        service.reportClose(List.of(new BatchContext(infinite, cycle, ACCOUNT, USER)), TODAY, false, true);

        verify(batchRunStore).markReported(today, infinite.id());
    }

    // --- 마감 리포트(reportClose) — 장 마감 알림·기준표 점검 ---

    // 활성 SOXL 전략이 당일 접수 주문을 가진 리포트 공통 stub
    private List<BatchContext> stubActiveReportTarget() {
        LocalDate today = LocalDate.now(FIXED);
        lenient().when(orderStore.findCurrentLedgerOrders(STRATEGY.id(), today)).thenReturn(List.of(anOrder()
                .accountId(ACCOUNT.id())
                .strategyCycleId(STRATEGY_CYCLE.id())
                .tradeDate(today)
                .orderLeg("BUY_LOC")
                .quantity(BigDecimal.valueOf(1))
                .price(PRICE)
                .status(OrderStatus.PLACED)
                .externalOrderId("ORD-A")
                .build()));
        lenient().when(cyclePositionStore.findLatestOneByStrategyId(STRATEGY.id())).thenReturn(Optional.of(NORMAL_HISTORY));
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        givenNoExecutions();
        return List.of(CONTEXT);
    }

    @Test
    void reportClose_notifyCloseWithActiveTarget_notifiesMarketCloseOnce() throws InterruptedException {
        List<BatchContext> contexts = stubActiveReportTarget();

        service.reportClose(contexts, TODAY, true, false);

        verify(tradingUserProfilePort, times(1)).findAllActive(); // 장 마감 알림은 사용자 목록 조회로 시작
    }

    @Test
    void reportClose_strategyFailure_keepsPlacedAndReturnsTicker() throws InterruptedException {
        List<BatchContext> contexts = stubActiveReportTarget();
        when(tossExecutionPort.getExecutions(any(), any(), any(), eq(ACCOUNT_REF))).thenThrow(new RuntimeException("체결 조회 장애"));

        assertThat(service.reportClose(contexts, TODAY, true, false)).containsExactly(StrategyTicker.SOXL);

        verify(batchRunStore, never()).recordPhase(TradingBatchJob.CLOSE, TODAY, TradingBatchPhase.DONE); // 매시 재시도가 이어받는다
        verify(eventPublisher).publishEvent(argThat((Object ev) -> ev instanceof TradingProblemEvent tee && USER.userId().equals(tee.userId())));
    }

    // 마감 리포트 실패가 원장 저장 전인지 후인지와 그때 나가야 할 사용자 문구
    enum ReportFailure {
        EXECUTION_LOOKUP(false), // 체결 조회 실패
        LEDGER_SAVE(false),      // 원장 저장 실패
        CYCLE_ROTATION(true),    // 저장 뒤 사이클 재등록 실패
        VR_ROLLOVER(true);       // 저장 뒤 VR 롤오버 실패

        final boolean ledgerSaved; // 원장 저장(리포트 마커)이 끝났는지

        ReportFailure(boolean ledgerSaved) { this.ledgerSaved = ledgerSaved; }
    }

    // 실패 지점 하나를 주입한 리포트 대상
    private List<BatchContext> stubFailingReport(ReportFailure failure) {
        List<BatchContext> contexts = stubActiveReportTarget();
        RuntimeException cause = new IllegalStateException("주입된 실패");
        lenient().doReturn(CancelOutcome.CANCELLED).when(brokerOrderPort).cancel(any(), any());
        switch (failure) {
            case EXECUTION_LOOKUP -> when(tossExecutionPort.getExecutions(any(), any(), any(), eq(ACCOUNT_REF))).thenThrow(cause);
            case LEDGER_SAVE -> doThrow(cause).when(cyclePositionStore).save(any());
            case CYCLE_ROTATION -> {
                // 보유 10주를 모두 팔아 사이클이 끝나고 새 사이클 생성이 실패한다
                when(cyclePositionStore.findLatestByCycleId(any(), anyInt())).thenReturn(List.of(NORMAL_HISTORY));
                when(tossExecutionPort.getExecutions(any(), any(), any(), eq(ACCOUNT_REF))).thenReturn(List.of(
                        new Execution(TODAY, StrategyTicker.SOXL, OrderDirection.SELL, 10, PRICE, PRICE.multiply(BigDecimal.TEN), "ORD-A")));
                doThrow(cause).when(cycleSnapshotCreator).createCycleAndSnapshot(any(), any(), any(), any());
                Strategy restarting = aStrategy().id(STRATEGY.id()).accountId(ACCOUNT.id()).cycleRestart(TradingFixtures.REINVEST_NONE).build();
                return List.of(new BatchContext(restarting, STRATEGY_CYCLE, ACCOUNT, USER));
            }
            case VR_ROLLOVER -> {
                Strategy vr = aStrategy().id(STRATEGY.id()).accountId(ACCOUNT.id()).type(StrategyType.VR).build();
                doThrow(cause).when(vrRolloverService).rollIfDue(any(), any(), any());
                return List.of(new BatchContext(vr, STRATEGY_CYCLE, ACCOUNT, USER));
            }
        }
        return contexts;
    }

    @ParameterizedTest
    @EnumSource(ReportFailure.class)
    void reportClose_failure_userMessageTellsWhetherLedgerIsSaved(ReportFailure failure) throws InterruptedException {
        service.reportClose(stubFailingReport(failure), TODAY, true, false);

        verify(batchRunStore, times(failure.ledgerSaved ? 1 : 0)).markReported(TODAY, STRATEGY.id());
        verify(eventPublisher, times(failure.ledgerSaved ? 1 : 0)).publishEvent(any(TradingReportReadyEvent.class));
        verify(eventPublisher).publishEvent(new TradingErrorEvent("주입된 실패")); // 관리자에게는 원문 그대로
        ArgumentCaptor<Object> events = ArgumentCaptor.forClass(Object.class);
        verify(eventPublisher, atLeastOnce()).publishEvent(events.capture());
        assertThat(events.getAllValues()).filteredOn(e -> e instanceof TradingProblemEvent)
                .containsExactly(new TradingProblemEvent(USER.userId(), "매매 오류 발생", "[%s SOXL %s] %s".formatted(ACCOUNT.nickname(),
                        (failure == ReportFailure.VR_ROLLOVER ? StrategyType.VR : STRATEGY.type()).getDescription(), failure.ledgerSaved
                        ? "결산은 끝났지만 후속 처리에서 오류가 발생했습니다. 관리자가 확인 중입니다."
                        : "체결 리포트 단계에서 오류가 발생했습니다. 관리자가 확인 중입니다.")));
    }

    // 분할을 반영하면서 닫은 날은 마커가 있어도 결산한 것이 아니다
    @Test
    void 리포트하는_사이_분할로_닫힌_날은_결산이_끝났다고_말하지_않는다() throws InterruptedException {
        List<BatchContext> contexts = stubActiveReportTarget();
        // 대상 선정 때는 환산 전이고, 체결을 조회하는 사이 환산이 그날을 닫는다
        when(tossExecutionPort.getExecutions(any(), any(), any(), eq(ACCOUNT_REF))).thenAnswer(_ -> {
            when(splitGuard.convertedAfter(List.of(STRATEGY.id()), TODAY)).thenReturn(Set.of(STRATEGY.id()));
            batchRunStore.markReported(TODAY, STRATEGY.id());
            return List.of();
        });

        service.reportClose(contexts, TODAY, true, false);

        verify(cyclePositionStore, never()).save(any());
        verify(eventPublisher, never()).publishEvent(any(TradingReportReadyEvent.class));
        verify(eventPublisher).publishEvent(new TradingProblemEvent(USER.userId(), "매매 오류 발생", "[%s SOXL %s] %s".formatted(ACCOUNT.nickname(),
                STRATEGY.type().getDescription(), "주식분할을 먼저 반영해 이 거래일의 체결을 원장에 기록하지 않았습니다. 관리자가 확인 중입니다.")));
    }

    // 저장 여부를 확인하지 못하면 결산이 끝났다고 말하지 않는다 — 관리자에게는 원래 원인이 간다
    @Test
    void reportClose_ledgerStateUnknown_keepsStageMessage() throws InterruptedException {
        List<BatchContext> contexts = stubFailingReport(ReportFailure.VR_ROLLOVER);
        // 저장 뒤에는 마커 조회가 모두 실패한다(대상 선정 때의 조회는 저장 전이라 성공)
        doAnswer(inv -> doThrow(new IllegalStateException("마커 조회 실패")).when(batchRunStore).isReported(any(), any()))
                .when(batchRunStore).markReported(any(), any());

        assertThatThrownBy(() -> service.reportClose(contexts, TODAY, true, false)).hasMessage("마커 조회 실패"); // 마무리(DONE 판정)의 조회 실패

        verify(eventPublisher).publishEvent(new TradingErrorEvent("주입된 실패"));
        verify(eventPublisher).publishEvent(new TradingProblemEvent(USER.userId(), "매매 오류 발생",
                "[%s SOXL %s] 체결 리포트 단계에서 오류가 발생했습니다. 관리자가 확인 중입니다.".formatted(ACCOUNT.nickname(), StrategyType.VR.getDescription())));
    }

    // 저장 뒤 실패도 자동 재시도에서는 사용자에게 알리지 않는다
    @ParameterizedTest
    @EnumSource(ReportFailure.class)
    void reportClose_retryFailure_neverAlertsUser(ReportFailure failure) throws InterruptedException {
        service.reportClose(stubFailingReport(failure), TODAY, false, true);

        verify(eventPublisher).publishEvent(new TradingErrorEvent("주입된 실패"));
        verify(eventPublisher, never()).publishEvent(argThat((Object ev) -> ev instanceof TradingProblemEvent));
    }

    // 자동 재시도의 실패는 관리자에게만 알린다 — 사용자는 첫 실패 때 이미 받았다
    @Test
    void reportClose_retryFailure_alertsAdminOnly() throws InterruptedException {
        List<BatchContext> contexts = stubActiveReportTarget();
        when(tossExecutionPort.getExecutions(any(), any(), any(), eq(ACCOUNT_REF))).thenThrow(new RuntimeException("체결 조회 장애"));

        service.reportClose(contexts, TODAY, false, true);

        verify(eventPublisher, atLeastOnce()).publishEvent(any(TradingErrorEvent.class));
        verify(eventPublisher, never()).publishEvent(argThat((Object ev) -> ev instanceof TradingProblemEvent tee && USER.userId().equals(tee.userId())));
    }

    // 지난 거래일이 미리포트인 전략은 오늘 리포트·VR 롤오버도 미룬다 — 체결이 빠진 원장으로 새 사이클을 열지 않는다
    @Test
    void reportClose_unreportedPastDay_defersReportAndRollover() throws InterruptedException {
        List<BatchContext> contexts = stubActiveReportTarget();
        when(batchRunStore.findUnreportedBefore(TODAY)).thenReturn(List.of(new UnreportedDay(STRATEGY.id(), TODAY.minusDays(1))));

        assertThat(service.reportClose(contexts, TODAY, false, true)).containsExactly(StrategyTicker.SOXL);

        verify(tossExecutionPort, never()).getExecutions(any(), any(), any(), any());
        verify(vrRolloverService, never()).rollIfDue(any(), any(), any());
        verify(batchRunStore, never()).recordPhase(TradingBatchJob.CLOSE, TODAY, TradingBatchPhase.DONE);
    }

    @Test
    void reportClose_notifyCloseFalse_doesNotNotifyMarketClose() throws InterruptedException {
        List<BatchContext> contexts = stubActiveReportTarget();

        service.reportClose(contexts, TODAY, false, false);

        verify(tradingUserProfilePort, never()).findAllActive();
    }

    @Test
    void reportClose_onlyPausedTargets_doesNotNotifyMarketClose() throws InterruptedException {
        stubPausedReport(pausedOrder(OrderStatus.PLACED, "ORD-P", "BUY_LOC"));

        service.reportClose(List.of(new BatchContext(PAUSED, PAUSED_CYCLE, ACCOUNT, USER)), TODAY, true, false);

        verify(tradingUserProfilePort, never()).findAllActive(); // 정지 전략만 리포트하는 날은 알림 없음
    }

    // PRIVACY 리포트 공통 — 기준표 점검 결과(report)만 달리해 리포터에 넘어가는 기준표를 비교한다
    private PrivacyTradeBase runPrivacyReport(com.kista.tradingcore.privacy.domain.model.PrivacyTradeValidationReport inspectResult) throws InterruptedException {
        LocalDate today = LocalDate.now(FIXED);
        Strategy privacy = aStrategy().accountId(ACCOUNT.id()).type(StrategyType.PRIVACY).build();
        StrategyCycle privacyCycle = aStrategyCycle()
                .strategyId(privacy.id())
                .strategyVersionId(UUID.randomUUID())
                .startAmount(new BigDecimal("1000.00"))
                .startDate(today.minusDays(1))
                .build();
        PrivacyTradeBase base = new PrivacyTradeBase(
                UUID.randomUUID(), new BigDecimal("20.00"), 10, BigDecimal.ZERO, new BigDecimal("20.00"), List.of());
        lenient().when(orderStore.findCurrentLedgerOrders(privacy.id(), today)).thenReturn(List.of(anOrder()
                .accountId(ACCOUNT.id())
                .strategyCycleId(privacyCycle.id())
                .tradeDate(today)
                .direction(OrderDirection.SELL)
                .orderLeg("SELL_LOC")
                .quantity(BigDecimal.valueOf(1))
                .price(PRICE)
                .status(OrderStatus.PLACED)
                .externalOrderId("ORD-PV")
                .build()));
        lenient().when(cyclePositionStore.findLatestOneByStrategyId(privacy.id())).thenReturn(Optional.of(NORMAL_HISTORY));
        givenConfirmedClose(StrategyTicker.SOXL, PRICE);
        givenNoExecutions();
        when(privacyTradePort.findTodayTrade(any())).thenReturn(Optional.of(base));
        when(privacyValidation.inspect(base)).thenReturn(inspectResult);

        service.reportClose(List.of(new BatchContext(privacy, privacyCycle, ACCOUNT, USER)), TODAY, false, false);
        return base;
    }

    @Test
    void reportClose_unusablePrivacyBase_passesNullBaseWithoutGuardAlert() throws InterruptedException {
        runPrivacyReport(missingSellReport());

        verify(reporter).recordAndNotify(eq(TODAY), any(), any(), any(), anyList(), isNull(), any()); // 기준표 null로 리포트
        verify(eventPublisher, never()).publishEvent(argThat((Object e) -> e instanceof TradingErrorEvent t
                && t.message().contains("장전 가드 발동"))); // screen 알림은 내지 않는다
    }

    @Test
    void reportClose_usablePrivacyBase_passesBaseToReporter() throws InterruptedException {
        PrivacyTradeBase base = runPrivacyReport(new com.kista.tradingcore.privacy.domain.model.PrivacyTradeValidationReport(List.of()));

        verify(reporter).recordAndNotify(eq(TODAY), any(), any(), any(), anyList(), eq(base), any()); // 양성 대조
    }

    // --- 정지 전략 마감 리포트 (CQ-25) ---

    private static final UUID PAUSED_ID = UUID.randomUUID();
    private static final Strategy PAUSED = aStrategy()
            .id(PAUSED_ID)
            .accountId(ACCOUNT.id())
            .status(StrategyStatus.PAUSED)
            .ticker(StrategyTicker.TQQQ)
            .build(); // 활성 전략(SOXL)과 다른 종목
    private static final StrategyCycle PAUSED_CYCLE = aStrategyCycle()
            .strategyId(PAUSED_ID)
            .strategyVersionId(STRATEGY_VERSION_ID)
            .startAmount(new BigDecimal("1000.00"))
            .startDate(LocalDate.now(FIXED).minusDays(1))
            .build();

    private Order pausedOrder(OrderStatus status, String externalId, String leg) {
        return anOrder()
                .accountId(ACCOUNT.id())
                .strategyCycleId(PAUSED_CYCLE.id())
                .tradeDate(LocalDate.now(FIXED))
                .ticker(StrategyTicker.TQQQ)
                .orderLeg(leg)
                .quantity(BigDecimal.valueOf(2))
                .price(PRICE)
                .status(status)
                .externalOrderId(externalId)
                .build();
    }

    // 정지 전략 리포트 공통 stub — 가격·잔고·체결 조회
    private void stubPausedReport(Order... orders) throws InterruptedException {
        LocalDate today = LocalDate.now(FIXED);
        lenient().when(marketCalendarPort.isMarketOpen(any())).thenReturn(true);
        lenient().when(orderStore.findCurrentLedgerOrders(PAUSED_ID, today)).thenReturn(List.of(orders));
        givenStartPrice(StrategyTicker.TQQQ, PRICE, PRICE);
        givenConfirmedClose(StrategyTicker.TQQQ, PRICE);
        lenient().when(cyclePositionStore.findLatestOneByStrategyId(PAUSED_ID)).thenReturn(Optional.of(positionOf(PAUSED_CYCLE, "1000.00", PRICE)));
        givenNoExecutions();
    }

    @Test
    void executeBatch_pausedWithCancelledPartialFill_isReportedAndRecordsFill() throws InterruptedException {
        LocalDate today = LocalDate.now(FIXED);
        Order cancelled = pausedOrder(OrderStatus.CANCELLED, "ORD-C", "BUY_LOC");
        stubPausedReport(cancelled);
        when(orderStore.findCancelledByCycleAndDate(PAUSED_CYCLE.id(), today)).thenReturn(List.of(cancelled));
        lenient().when(tossExecutionPort.getExecutions(any(), any(), any(), eq(ACCOUNT_REF))).thenReturn(List.of(
                new Execution(today, StrategyTicker.TQQQ, OrderDirection.BUY, 1, PRICE, PRICE, "ORD-C")));

        placeAndReport(List.of(new BatchContext(PAUSED, PAUSED_CYCLE, ACCOUNT, USER)), TODAY);

        verify(orderStore).markFilled(cancelled.id(), BigDecimal.ONE, PRICE.setScale(2), OrderStatus.CANCELLED);
        verify(cyclePositionStore).save(argThat(p -> p.strategyCycleId().equals(PAUSED_CYCLE.id())));
        verify(vrRolloverService, never()).rollIfDue(any(), any(), any());
    }

    @Test
    void executeBatch_archivedWithPlacedOrder_isReportedAsNonActiveWithoutStatusWriteOrRotation() throws InterruptedException {
        // 보관 직전 접수분 체결 — 정지 전략과 같은 리포트 경로(원장 기록만), 상태 쓰기·롤오버·신규 사이클 없음
        LocalDate today = LocalDate.now(FIXED);
        Strategy archived = PAUSED.withStatus(StrategyStatus.ARCHIVED);
        Order placed = pausedOrder(OrderStatus.PLACED, "ORD-A", "BUY_LOC");
        stubPausedReport(placed);

        placeAndReport(List.of(new BatchContext(archived, PAUSED_CYCLE, ACCOUNT, USER)), TODAY);

        verify(cyclePositionStore).save(argThat(p -> p.strategyCycleId().equals(PAUSED_CYCLE.id())));
        verify(batchRunStore).markReported(today, PAUSED_ID);
        verify(strategyStore, never()).save(any()); // 상태 쓰기 없음
        verify(strategyStore, never()).updateStatusUnlessArchived(any(), any());
        verify(cycleSnapshotCreator, never()).createCycleAndSnapshot(any(), any(), any(), any());
        verify(vrRolloverService, never()).rollIfDue(any(), any(), any());
    }

    @Test
    void executeBatch_pausedWithAlreadyFilledPlacedOrder_isPassedAsMainOrder() throws InterruptedException {
        LocalDate today = LocalDate.now(FIXED);
        Order placed = pausedOrder(OrderStatus.PLACED, "ORD-P", "BUY_LOC");
        stubPausedReport(placed);
        lenient().when(tossExecutionPort.getExecutions(any(), any(), any(), eq(ACCOUNT_REF))).thenReturn(List.of(
                new Execution(today, StrategyTicker.TQQQ, OrderDirection.BUY, 2, PRICE, PRICE.multiply(BigDecimal.TWO), "ORD-P")));

        placeAndReport(List.of(new BatchContext(PAUSED, PAUSED_CYCLE, ACCOUNT, USER)), TODAY);

        verify(orderStore).markFilled(placed.id(), BigDecimal.valueOf(2), PRICE.setScale(2), OrderStatus.FILLED);
    }

    @Test
    void executeBatch_onlyPausedStrategies_stillReportsAndRecordsDone() throws InterruptedException {
        LocalDate today = LocalDate.now(FIXED);
        stubPausedReport(pausedOrder(OrderStatus.PLACED, "ORD-P", "BUY_LOC"));

        placeAndReport(List.of(new BatchContext(PAUSED, PAUSED_CYCLE, ACCOUNT, USER)), TODAY);

        InOrder inOrder = inOrder(tossExecutionPort, batchRunStore);
        inOrder.verify(tossExecutionPort).getExecutions(any(), any(), any(), eq(ACCOUNT_REF));
        inOrder.verify(batchRunStore).recordPhase(TradingBatchJob.CLOSE, today, TradingBatchPhase.DONE);
        verify(brokerOrderPort, never()).place(any(), any()); // 접수 없음
    }

    @Test
    void executeBatch_pausedAlreadyReported_isSkipped() throws InterruptedException {
        LocalDate today = LocalDate.now(FIXED);
        stubPausedReport(pausedOrder(OrderStatus.PLACED, "ORD-P", "BUY_LOC"));
        when(batchRunStore.isReported(today, PAUSED_ID)).thenReturn(true);

        placeAndReport(List.of(new BatchContext(PAUSED, PAUSED_CYCLE, ACCOUNT, USER)), TODAY);

        verify(tossExecutionPort, never()).getExecutions(any(), any(), any(), any());
        verify(batchRunStore).recordPhase(TradingBatchJob.CLOSE, today, TradingBatchPhase.DONE);
    }

    @Test
    void executeBatch_pausedOnlyTicker_closingPriceFetchedForPausedTargets() throws InterruptedException {
        stubPausedReport(pausedOrder(OrderStatus.PLACED, "ORD-P", "BUY_LOC")); // 정지 TQQQ 전용
        stubExistingPlannedFlow(); // 활성 SOXL (같은 매처 stub을 뒤에서 덮어쓴다)
        // 종가 조회를 티커 목록별로 구분 — TQQQ 포함 목록은 TQQQ 종가만, 그 외는 SOXL 종가만 돌려준다
        BigDecimal tqqqClose = new BigDecimal("33.00");
        lenient().when(marketData.confirmedBars(argThat(t -> t != null && t.contains(StrategyTicker.TQQQ)), any(LocalDate.class)))
                .thenReturn(bars(Map.of(StrategyTicker.TQQQ, tqqqClose)));
        lenient().when(marketData.confirmedBars(argThat(t -> t != null && !t.contains(StrategyTicker.TQQQ)), any(LocalDate.class)))
                .thenReturn(bars(Map.of(StrategyTicker.SOXL, PRICE)));

        placeAndReport(List.of(CONTEXT,
                new BatchContext(PAUSED, PAUSED_CYCLE, ACCOUNT, USER)), TODAY);

        // 정지 전략 포지션은 정지 대상 종가(TQQQ)로 저장된다
        verify(cyclePositionStore).save(argThat(pos -> pos.strategyCycleId().equals(PAUSED_CYCLE.id())
                && tqqqClose.compareTo(pos.closingPrice()) == 0));

        // 종가는 활성·정지 대상 전 종목을 한 번에 조회한다(정지 대상 TQQQ 포함)
        verify(marketData, times(1)).confirmedBars(anyCollection(), any(LocalDate.class));
        verify(marketData).confirmedBars(argThat(t -> t.contains(StrategyTicker.TQQQ)), any(LocalDate.class));
    }

    @Test
    void executeBatch_holiday_noPausedReport() throws InterruptedException {
        when(marketCalendarPort.isMarketOpen(any())).thenReturn(false);

        service.placeClose(List.of(new BatchContext(PAUSED, PAUSED_CYCLE, ACCOUNT, USER)), TODAY);

        verify(orderStore, never()).findCurrentLedgerOrders(any(), any());
        verify(tossExecutionPort, never()).getExecutions(any(), any(), any(), any());
        verify(batchRunStore).recordPhase(TradingBatchJob.CLOSE, LocalDate.now(FIXED), TradingBatchPhase.DONE);
    }

    @Test
    void resumeCloseReport_pausedVrWithoutOrders_isNotTarget_pausedWithOrdersIs() throws InterruptedException {
        LocalDate today = LocalDate.now(FIXED);
        Strategy pausedVr = aStrategy()
                .accountId(ACCOUNT.id())
                .type(StrategyType.VR)
                .status(StrategyStatus.PAUSED)
                .ticker(StrategyTicker.TQQQ)
                .build();
        StrategyCycle vrCycle = aStrategyCycle()
                .strategyId(pausedVr.id())
                .strategyVersionId(STRATEGY_VERSION_ID)
                .startAmount(new BigDecimal("1000.00"))
                .startDate(LocalDate.now(FIXED).minusDays(1))
                .build();
        when(orderStore.findCurrentLedgerOrders(pausedVr.id(), today)).thenReturn(List.of());
        when(orderStore.findCurrentLedgerOrders(PAUSED_ID, today)).thenReturn(List.of(pausedOrder(OrderStatus.PLACED, "ORD-P", "BUY_LOC")));
        givenStartPrice(StrategyTicker.TQQQ, PRICE, PRICE);
        givenConfirmedClose(StrategyTicker.TQQQ, PRICE);
        when(cyclePositionStore.findLatestOneByStrategyId(PAUSED_ID)).thenReturn(Optional.of(positionOf(PAUSED_CYCLE, "1000.00", PRICE)));
        givenNoExecutions();

        service.reportClose(List.of(new BatchContext(pausedVr, vrCycle, ACCOUNT, USER),
                new BatchContext(PAUSED, PAUSED_CYCLE, ACCOUNT, USER)), TODAY, false, true);

        verify(cyclePositionStore).save(argThat(p -> p.strategyCycleId().equals(PAUSED_CYCLE.id())));
        verify(cyclePositionStore, never()).save(argThat(p -> p.strategyCycleId().equals(vrCycle.id())));
        verify(tossExecutionPort, times(1)).getExecutions(any(), any(), any(), eq(ACCOUNT_REF));
    }

    // 계좌 예산 락 구간 안에서만 true — 승인분 PLANNED 저장이 락 안에서 커밋되는지 검증용
    private static AtomicBoolean trackLockHeld(AccountBudgetLock lock) throws InterruptedException {
        AtomicBoolean held = new AtomicBoolean();
        doAnswer(invocation -> {
            held.set(true);
            try {
                return invocation.callRealMethod();
            } finally {
                held.set(false);
            }
        }).when(lock).call(any(), any());
        return held;
    }

    @Test
    void prevClosesUseUsSessionDateOfKstTradeDate() throws Exception {
        givenMarketOpen();
        givenStartPrice(StrategyTicker.SOXL, PRICE, PRICE);
        List<BatchContext> contexts = List.of(CONTEXT);
        ArgumentCaptor<LocalDate> sessionDate = ArgumentCaptor.forClass(LocalDate.class);

        service.placeOpen(contexts, OPEN_TRADE_DATE);
        service.placeClose(contexts, TODAY);

        verify(marketData, times(2)).closesBefore(anyCollection(), sessionDate.capture());
        assertThat(sessionDate.getAllValues()).containsExactly(
                OPEN_TRADE_DATE.minusDays(1), // 개장: 내일 KST 거래일의 미국 세션
                LocalDate.now(FIXED).minusDays(1));                           // 마감: 오늘 KST 거래일의 미국 세션
    }
}
