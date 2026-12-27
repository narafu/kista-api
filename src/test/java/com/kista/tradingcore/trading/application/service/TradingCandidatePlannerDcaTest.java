package com.kista.tradingcore.trading.application.service;

import org.springframework.transaction.support.TransactionOperations;
import com.kista.tradingcore.trading.application.event.TradingProblemEvent;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.matching.domain.strategy.DcaInput;
import com.kista.shared.kernel.DcaSkipReason;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.broker.domain.model.PriceSnapshot;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.shared.kernel.DcaIndicator;
import com.kista.shared.kernel.DcaOperator;
import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.matching.domain.model.DcaCondition;
import com.kista.tradingcore.matching.domain.model.DcaRule;
import com.kista.tradingcore.matching.domain.strategy.DcaCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import com.kista.tradingcore.support.TradingFixtures;
import com.kista.tradingcore.trading.application.event.InsufficientBalanceEvent;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.adapter.out.persistence.TradingBatchRunStore;
import com.kista.tradingcore.trading.application.service.support.TradingBalanceLoader;
import com.kista.tradingcore.trading.application.service.support.TradingBatchGuard;
import com.kista.tradingcore.trading.application.service.support.TradingOrderPlanner;
import com.kista.tradingcore.trading.application.service.support.TradingParallelRunner;
import com.kista.tradingcore.trading.domain.model.BatchContext;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.Mockito.doThrow;
import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static com.kista.tradingcore.support.TradingFixtures.anOrder;
import static com.kista.tradingcore.support.TradingFixtures.stockDcaRule;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import java.util.Arrays;

// DCA 후보의 저장 후 ORDERED 이력 기록 — 원장 상한과 무관하게 저장
class TradingCandidatePlannerDcaTest {

    static final LocalDate DAY = LocalDate.of(2026, 10, 14);

    OrderStore orderStore = mock(OrderStore.class);
    TradingOrderPlanner orderPlanner = mock(TradingOrderPlanner.class);
    // DCA도 시드 점유 전략 — 실제 원장 상한을 연결하고 원장 예수금은 cyclePositionStore로 stub한다
    CyclePositionStore cyclePositionStore = mock(CyclePositionStore.class);
    StrategyLedgerBudget ledgerBudget;
    ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    DcaExecutionRecorder recorder = mock(DcaExecutionRecorder.class);
    TradingCandidatePlanner planner;
    BatchContext ctx;
    StrategyCycleStore strategyCycleStore = mock(StrategyCycleStore.class);
    PlannedOrder planned;

    @BeforeEach
    void setUp() {
        ledgerBudget = new StrategyLedgerBudget(cyclePositionStore, orderStore, mock(TradingBatchRunStore.class), STRATEGIES);
        planner = new TradingCandidatePlanner(orderStore, null, orderPlanner, null, STRATEGIES, ledgerBudget, null,
                publisher, new TradingBatchGuard(publisher), new AccountBudgetLock(), mock(DcaPlanInputCollector.class), recorder,
                new TradingParallelRunner(0), strategyCycleStore,
                activeStrategies(), TransactionOperations.withoutTransaction());
        TradingAccount account = TradingFixtures.tradingAccount(UUID.randomUUID(), UUID.randomUUID());
        Strategy strategy = aStrategy()
                .accountId(account.id())
                .type(StrategyType.DCA)
                .ticker(StrategyTicker.UPRO)
                .build();
        StrategyCycle cycle = aStrategyCycle()
                .strategyId(strategy.id())
                .strategyVersionId(UUID.randomUUID())
                .startAmount(BigDecimal.ZERO)
                .startDate(LocalDate.of(2026, 10, 1))
                .build();
        when(strategyCycleStore.requireLatestByStrategyId(strategy.id())).thenReturn(cycle);
        ctx = new BatchContext(strategy, cycle, account, TradingFixtures.tradingUserProfile(account.userId()));
        planned = PlannedOrder.of(DAY, StrategyTicker.UPRO, OrderType.MOC, OrderDirection.BUY, 3,
                new BigDecimal("91.48"), OrderTiming.AT_CLOSE, "DCA_" + KEY);
    }

    static final BigDecimal REFERENCE = new BigDecimal("87.12"); // DCA 주문 기준가
    static final String KEY = "11111111-1111-1111-1111-111111111111";

    private TradingCandidatePlanner.CyclePlanCandidate candidate() {
        return new TradingCandidatePlanner.CyclePlanCandidate(
                new TradingCandidatePlanner.CycleState(ctx, LEDGER, null, null, null), List.of(planned), false, Map.of("DCA_" + KEY, REFERENCE), null);
    }

    static final CycleOrderStrategies STRATEGIES = new CycleOrderStrategies(List.of(new DcaCycleOrderStrategy()));
    static final String KEY2 = "22222222-2222-2222-2222-222222222222";
    static final BigDecimal PREMARKET = new BigDecimal("95.00");
    static final AccountBalance LEDGER = new AccountBalance(10, new BigDecimal("80.00"), BigDecimal.ZERO); // 원장 10주 평단 80

    DcaPlanInputCollector collector = mock(DcaPlanInputCollector.class);
    TradingBalanceLoader balanceLoader = mock(TradingBalanceLoader.class);

    // 실제 CycleOrderComputer·DCA 커널로 plan() 정규 경로를 태우고 수집기만 스텁한다
    private TradingCandidatePlanner wiredPlanner() {
        CycleOrderComputer computer = TestCycleOrderComputers.create(STRATEGIES, null, null, null, orderStore, mock(com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient.class), mock(com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort.class));
        return new TradingCandidatePlanner(orderStore, computer, orderPlanner, null, STRATEGIES, ledgerBudget,
                balanceLoader, publisher, new TradingBatchGuard(publisher), new AccountBudgetLock(), collector, recorder,
                new TradingParallelRunner(0), strategyCycleStore,
                activeStrategies(), TransactionOperations.withoutTransaction());
    }

    // 원장 LEDGER를 담은 새 행
    private CyclePosition position() {
        return aCyclePosition().strategyCycleId(ctx.currentCycle().id()).deposit(LEDGER.deposit())
                .holdings(LEDGER.holdings()).avgPrice(LEDGER.avgPrice()).build();
    }

    // 계획 뒤 주식분할을 반영하면 새 원장 행이 생긴다 — 옛 수량·가격으로 계산한 주문은 저장하지 않는다
    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void 계획_뒤_원장에_새_행이_생겼으면_주문을_저장하지_않는다(boolean appended) throws Exception {
        stubCollected(Map.of(), stockDcaRule(KEY2, OrderDirection.SELL, "300", OrderType.MOO));
        stubLedgerHoldings(10);
        CyclePosition planned = position();
        when(balanceLoader.loadPositionOrThrow(ctx.strategy())).thenReturn(planned);
        List<TradingCandidatePlanner.CyclePlanCandidate> candidates = collectOpen();
        if (appended) when(balanceLoader.loadPositionOrThrow(ctx.strategy())).thenReturn(position()); // 값이 같아도 다른 행이다

        wiredPlanner().saveAllocatedOrders(candidates, DAY);

        verify(orderPlanner, times(appended ? 0 : 1)).savePlannedOrders(any(), any(), any());
        verify(publisher, times(appended ? 1 : 0)).publishEvent(any(TradingProblemEvent.class));
    }

    private void stubCollected(Map<String, Order> recoveries, DcaRule... rules) {
        when(balanceLoader.loadPositionOrThrow(ctx.strategy())).thenReturn(position());
        when(orderStore.findPlannedOrPlacedByCycleAndDate(ctx.currentCycle().id(), DAY)).thenReturn(List.of());
        List<DcaCycleOrderStrategy.DcaRuleInputs> due = Arrays.stream(rules)
                .map(r -> new DcaCycleOrderStrategy.DcaRuleInputs(r, Currency.USD, List.of(REFERENCE), LEDGER,
                        r.direction() == OrderDirection.SELL ? BigDecimal.TEN : null, null, PREMARKET,
                        r.direction() == OrderDirection.BUY ? new BigDecimal("999999999999") : null))
                .toList();
        when(collector.collect(eq(ctx), eq(DAY), any(), eq(List.of()), eq(PREMARKET), eq(LEDGER)))
                .thenReturn(new DcaCollected(new DcaInput(due), recoveries));
    }

    private List<TradingCandidatePlanner.CyclePlanCandidate> collectOpen() throws Exception {
        return wiredPlanner().collectOpenCandidates(List.of(ctx), Map.of(PriceKey.of(ctx), new PriceSnapshot(PREMARKET, REFERENCE)), null, DAY);
    }

    @Test
    void DCA_같은_MOO에_BUY와_SELL_규칙이_모두_주문된다() throws Exception {
        stubCollected(Map.of(), stockDcaRule(KEY, OrderDirection.BUY, "300", OrderType.MOO),
                stockDcaRule(KEY2, OrderDirection.SELL, "300", OrderType.MOO));

        List<TradingCandidatePlanner.CyclePlanCandidate> candidates = collectOpen();

        TradingCandidatePlanner.CyclePlanCandidate candidate = candidates.getFirst();
        // BUY 기준가 = max(전일 87.12, 현재 95) = 95 → 300/95 = 3주, SELL 기준가 = 전일 종가 87.12 → 3주
        assertThat(candidate.creatableOrders()).extracting(PlannedOrder::orderLeg, PlannedOrder::direction, PlannedOrder::quantity)
                .containsExactly(tuple("DCA_" + KEY, OrderDirection.BUY, 3), tuple("DCA_" + KEY2, OrderDirection.SELL, 3));
        assertThat(candidate.dcaReferencePrices()).isEqualTo(Map.of("DCA_" + KEY, PREMARKET, "DCA_" + KEY2, REFERENCE));
        verifyNoInteractions(recorder);
    }

    @Test
    void DCA_조건미충족_규칙은_skip_이력_나머지는_주문() throws Exception {
        // 평단 80 × 0.95 = 76 < 기준가 → AVG_PRICE ≤ −5% 미충족
        stubCollected(Map.of(), stockDcaRule(KEY, OrderDirection.BUY, "300", OrderType.MOO,
                        new DcaCondition(DcaIndicator.AVG_PRICE, DcaOperator.LTE, null, new BigDecimal("-5"))),
                stockDcaRule(KEY2, OrderDirection.SELL, "300", OrderType.MOO));

        List<TradingCandidatePlanner.CyclePlanCandidate> candidates = collectOpen();

        assertThat(candidates.getFirst().creatableOrders()).extracting(PlannedOrder::orderLeg).containsExactly("DCA_" + KEY2);
        verify(recorder).recordSkipped(eq(ctx), eq(DAY), eq(KEY), eq(OrderDirection.BUY), eq(DcaSkipReason.CONDITION_NOT_MET), anyString(), any());
        verify(recorder, never()).recordSkipped(any(), any(), eq(KEY2), any(), any(), any(), any());
    }

    @Test
    void DCA_수집기가_돌려준_복구_대상은_ORDERED로_기록한다() throws Exception {
        Order existing = anOrder()
                .accountId(ctx.account().id())
                .strategyCycleId(ctx.currentCycle().id())
                .tradeDate(DAY)
                .ticker(StrategyTicker.UPRO)
                .orderType(OrderType.MOO)
                .timing(OrderTiming.AT_OPEN)
                .orderLeg("DCA_" + KEY)
                .quantity(BigDecimal.valueOf(3))
                .price(new BigDecimal("91.48"))
                .status(OrderStatus.FILLED)
                .externalOrderId("E1")
                .filledQuantity(BigDecimal.valueOf(3))
                .filledPrice(new BigDecimal("88.00"))
                .build();
        stubCollected(Map.of(KEY, existing));

        List<TradingCandidatePlanner.CyclePlanCandidate> candidates = collectOpen();

        verify(recorder).recordOrdered(ctx, DAY, KEY, existing, null);
        assertThat(candidates).allSatisfy(c -> assertThat(c.creatableOrders()).isEmpty());
    }

    private void stubLedgerDeposit(String deposit) {
        when(cyclePositionStore.findLatestOne(ctx.currentCycle().id())).thenReturn(Optional.of(CyclePosition.tradeSnapshot(
                ctx.currentCycle().id(), new AccountBalance(0, null, new BigDecimal(deposit)), null)));
    }

    @Test
    void dca_buy_over_ledger_is_rejected_and_not_saved() throws Exception {
        stubLedgerDeposit("100"); // 3주 × 91.48 = 274.44 > 원장 100
        when(orderStore.findPlannedOrPlacedByCycleAndDate(ctx.currentCycle().id(), DAY)).thenReturn(List.of());

        TradingCandidatePlanner.SaveAllocationResult result = planner.saveAllocatedOrders(List.of(candidate()), DAY);

        assertThat(result.savedContexts()).doesNotContain(ctx);
        verify(orderPlanner, never()).savePlannedOrders(any(), any(), any());
        // 회차가 이력 없이 사라지지 않게 규칙 단위 skip으로 남긴다 — 일반 잔고 부족 알림과 중복 발행하지 않는다
        verify(recorder).recordSkipped(ctx, DAY, KEY, OrderDirection.BUY, DcaSkipReason.INSUFFICIENT_BALANCE,
                "매수 합계 필요 $274.44(지정가 기준) > 가용 $100.00", REFERENCE);
        verify(publisher, never()).publishEvent(any(InsufficientBalanceEvent.class));
    }

    private TradingCandidatePlanner.CyclePlanCandidate sellCandidate(int quantity) {
        PlannedOrder sell = PlannedOrder.of(DAY, StrategyTicker.UPRO, OrderType.MOC, OrderDirection.SELL, quantity,
                REFERENCE, OrderTiming.AT_CLOSE, "DCA_" + KEY2);
        return new TradingCandidatePlanner.CyclePlanCandidate(
                new TradingCandidatePlanner.CycleState(ctx, LEDGER, null, null, null), List.of(sell), false, Map.of("DCA_" + KEY2, REFERENCE), null);
    }

    private void stubLedgerHoldings(int holdings) {
        when(cyclePositionStore.findLatestOne(ctx.currentCycle().id())).thenReturn(Optional.of(CyclePosition.tradeSnapshot(
                ctx.currentCycle().id(), new AccountBalance(holdings, new BigDecimal("80.00"), BigDecimal.ZERO), null)));
        when(orderStore.findPlannedOrPlacedByCycleAndDate(ctx.currentCycle().id(), DAY)).thenReturn(List.of());
    }

    @Test
    void sell_is_dropped_when_shares_were_withdrawn_after_planning() throws Exception {
        stubLedgerHoldings(4); // 계획 때 10주 → 인출로 4주, 매도 계획 5주

        TradingCandidatePlanner.SaveAllocationResult result = planner.saveAllocatedOrders(List.of(sellCandidate(5)), DAY);

        assertThat(result.savedContexts()).doesNotContain(ctx);
        verify(orderPlanner, never()).savePlannedOrders(any(), any(), any());
        verify(recorder).recordSkipped(ctx, DAY, KEY2, OrderDirection.SELL, DcaSkipReason.INSUFFICIENT_HOLDINGS,
                "계획 뒤 보유 수량이 줄어듦", REFERENCE);
    }

    @Test
    void sell_within_reduced_holdings_is_saved() throws Exception {
        stubLedgerHoldings(5);

        TradingCandidatePlanner.SaveAllocationResult result = planner.saveAllocatedOrders(List.of(sellCandidate(5)), DAY);

        assertThat(result.savedContexts()).contains(ctx);
        verify(recorder, never()).recordSkipped(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void dca_buy_within_ledger_is_saved_then_recorded_ordered_with_reference_price() throws Exception {
        stubLedgerDeposit("1000");
        Order saved = anOrder()
                .accountId(ctx.account().id())
                .strategyCycleId(ctx.currentCycle().id())
                .tradeDate(DAY)
                .ticker(StrategyTicker.UPRO)
                .orderType(OrderType.MOC)
                .orderLeg("DCA_" + KEY)
                .quantity(BigDecimal.valueOf(3))
                .price(new BigDecimal("91.48"))
                .build();
        // 저장 전 재확인은 빈 목록, 이후 조회(원장 잔여·ORDERED 기록)는 저장된 주문
        when(orderStore.findPlannedOrPlacedByCycleAndDate(ctx.currentCycle().id(), DAY)).thenReturn(List.of(), List.of(saved));

        TradingCandidatePlanner.SaveAllocationResult result = planner.saveAllocatedOrders(List.of(candidate()), DAY);

        assertThat(result.savedContexts()).contains(ctx);
        verify(orderPlanner).savePlannedOrders(List.of(planned), ctx.account(), ctx.currentCycle().id());
        verify(recorder).recordOrdered(ctx, DAY, KEY, saved, REFERENCE);
        verify(publisher, never()).publishEvent(any(InsufficientBalanceEvent.class));
    }

    // 저장 직전 재확인에서 전략이 여전히 ACTIVE인 저장소
    private static StrategyStore activeStrategies() {
        StrategyStore strategyStore = mock(StrategyStore.class);
        when(strategyStore.lockIfActive(any())).thenReturn(true);
        return strategyStore;
    }

    @Test
    void DCA_주문은_저장됐고_이력_기록만_실패하면_관리자에게만_알린다() throws Exception {
        stubLedgerDeposit("1000");
        Order saved = anOrder().strategyCycleId(ctx.currentCycle().id()).tradeDate(DAY).orderLeg("DCA_" + KEY)
                .quantity(BigDecimal.ONE).price(new BigDecimal("91.48")).build();
        when(orderStore.findPlannedOrPlacedByCycleAndDate(ctx.currentCycle().id(), DAY)).thenReturn(List.of(), List.of(saved));
        doThrow(new IllegalStateException("이력 저장 실패")).when(recorder).recordOrdered(any(), any(), any(), any(), any());

        planner.saveAllocatedOrders(List.of(candidate()), DAY);

        verify(publisher).publishEvent(new TradingErrorEvent("이력 저장 실패"));
        verify(publisher, never()).publishEvent(any(TradingProblemEvent.class));
    }

    @Test
    void DCA_주문이_빠졌는데_기록이_실패하면_사용자에게도_주문_건너뜀을_알린다() throws Exception {
        stubLedgerDeposit("100");
        when(orderStore.findPlannedOrPlacedByCycleAndDate(ctx.currentCycle().id(), DAY)).thenReturn(List.of());
        doThrow(new IllegalStateException("이력 저장 실패")).when(recorder).recordSkipped(any(), any(), any(), any(), any(), any(), any());

        planner.saveAllocatedOrders(List.of(candidate()), DAY);

        verify(publisher).publishEvent(new TradingErrorEvent("이력 저장 실패"));
        verify(publisher).publishEvent(new TradingProblemEvent(ctx.userProfile().userId(), "주문 건너뜀",
                "[%s UPRO 적립식 분할매매] 이번 DCA 주문 1건을 내지 않았습니다.".formatted(ctx.account().nickname())));
    }
}
