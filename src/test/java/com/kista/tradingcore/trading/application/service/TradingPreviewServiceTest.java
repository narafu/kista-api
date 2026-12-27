package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.matching.domain.model.PlanState;
import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.anAccount;
import static com.kista.tradingcore.support.TradingFixtures.anOrder;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static com.kista.shared.support.FixedClockTestConfig.FIXED;
import com.kista.tradingcore.account.domain.model.Account;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import com.kista.tradingcore.trading.domain.model.NextOrdersPreview;
import com.kista.tradingcore.trading.domain.model.NextOrdersPreview.SkipReason;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.matching.domain.model.VrPosition;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.broker.application.port.output.MarginPort;
import com.kista.shared.kernel.Broker;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StockSplitStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategy;
import com.kista.tradingcore.support.TradingFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.OrderPreviewWarning;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import com.kista.tradingcore.broker.application.port.output.SellableQuantityPort;
import com.kista.tradingcore.broker.domain.model.SellableQuantity;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.domain.model.BrokerCandle;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import com.kista.tradingcore.matching.domain.strategy.DcaCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.InfiniteCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.PrivacyCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.VrCycleOrderStrategy;
import com.kista.tradingcore.trading.adapter.out.persistence.DcaExecutionStore;
import com.kista.tradingcore.trading.application.port.output.FearGreedIndexPort;
import com.kista.tradingcore.trading.application.service.support.TradingBalanceLoader;
import java.util.HashMap;

@ExtendWith(MockitoExtension.class)
class TradingPreviewServiceTest {

    @Mock AccountPort accountPort;
    @Mock StrategyStore strategyStore;
    @Mock StrategyCycleStore strategyCycleStore;
    @Mock OrderStore orderStore;
    @Mock CyclePositionStore cyclePositionStore;
    @Mock StockSplitStore splitStore;
    @Mock StrategyOrderPlanBuilder planBuilder;
    @Mock StrategyLedgerBudget ledgerBudget;
    @Mock TradingPriceFetcher priceFetcher;
    @Mock MarginPort marginPort;
    @Mock SellableQuantityPort sellableQuantityPort;
    @Mock MarketCalendarPort marketCalendarPort;

    TradingPreviewService service;

    static final Account ACCOUNT = TradingFixtures.stockAccount(UUID.randomUUID(), UUID.randomUUID());
    static final TradingAccount TRADING_ACCOUNT = TradingAccount.from(ACCOUNT); // 서비스가 소유권 검증 후 변환해 넘기는 투영

    static final Strategy STRATEGY = aStrategy().accountId(ACCOUNT.id()).build();

    // startDate는 항상 과거로 고정 — LocalDate.now(FIXED)를 쓰면 KST 00:00~04:30 사이 테스트 실행 시
    // 다음 거래일 계산이 오늘 날짜를 반환해 신규 SCHEDULED_START_NOT_REACHED skip과 경합하는 flaky 테스트가 됨
    static final StrategyCycle STRATEGY_CYCLE = aStrategyCycle()
            .strategyId(STRATEGY.id())
            .strategyVersionId(UUID.randomUUID())
            .startAmount(new BigDecimal("1000.00"))
            .startDate(LocalDate.now(FIXED).minusDays(7))
            .build();

    // 이미 저장된 주문 제외 판정용 — 계산 커널은 쓰지 않는다
    static final CycleOrderStrategies STRATEGIES = new CycleOrderStrategies(List.of(
            new InfiniteCycleOrderStrategy(null, null), new PrivacyCycleOrderStrategy(null),
            new VrCycleOrderStrategy(null), new DcaCycleOrderStrategy()));

    @BeforeEach
    void setUp() {
        // 브로커 조회는 경고 전용 포트(MarginPort·SellableQuantityPort)뿐이다 — 매매 판정에는 쓰지 않는다
        service = new TradingPreviewService(accountPort, strategyStore, strategyCycleStore, orderStore, cyclePositionStore, splitStore, planBuilder,
                STRATEGIES, ledgerBudget, priceFetcher, marginPort, sellableQuantityPort, marketCalendarPort, FIXED);
        lenient().when(marketCalendarPort.isMarketOpen(any())).thenReturn(true); // 기본은 개장일
        lenient().when(priceFetcher.fetchPrevCloses(any())).thenReturn(Map.of());
        // 원장 상한은 모든 전략에 적용된다 — 기본은 넉넉한 잔여로 주문을 그대로 통과시킨다 (개별 테스트가 재스텁)
        lenient().when(ledgerBudget.remaining(any(), any(), any(), any())).thenReturn(new BigDecimal("1000000"));
        lenient().when(ledgerBudget.fit(any(), any(), any())).thenAnswer(inv -> {
            List<PlannedOrder> orders = inv.getArgument(1);
            return new StrategyLedgerBudget.LedgerFit(orders, BigDecimal.ZERO, false, false);
        });
        lenient().when(strategyStore.findByIdOrThrow(STRATEGY.id())).thenReturn(STRATEGY);
        lenient().when(accountPort.requireOwnedAccount(ACCOUNT.id(), ACCOUNT.userId())).thenReturn(ACCOUNT);
        lenient().when(strategyCycleStore.findLatestByStrategyId(STRATEGY.id())).thenReturn(Optional.of(STRATEGY_CYCLE));
        // preview()는 이제 previewBatch()에 위임한다 — 단건 preview() 테스트도 배치 조회 스텁이 필요
        lenient().when(strategyStore.findByAccountId(ACCOUNT.id())).thenReturn(List.of(STRATEGY));
        lenient().when(strategyCycleStore.findLatestByStrategyIds(List.of(STRATEGY.id())))
                .thenReturn(Map.of(STRATEGY.id(), STRATEGY_CYCLE));
        lenient().when(orderStore.findPlannedOrPlacedByCycleAndDate(any(), any())).thenReturn(List.of());
        lenient().when(orderStore.findPlannedOrPlacedByCycleIdsAndDate(any(), any())).thenReturn(Map.of());
        // 기본은 매도가 막히지 않을 만큼 넉넉한 보유
        lenient().when(cyclePositionStore.findLatestByCycleIds(any())).thenAnswer(inv -> {
            Map<UUID, CyclePosition> positions = new HashMap<>();
            inv.<Collection<UUID>>getArgument(0).forEach(id -> positions.put(id, holding(id, 1000)));
            return positions;
        });
        lenient().when(orderStore.sumPlannedBuyByAccountAndDate(any(), any())).thenReturn(BigDecimal.ZERO);
    }

    @Test
    void preview_returnsNoLedgerCheck_whenPlanHasNoBuyOrders() {
        PlannedOrder sellOrder = PlannedOrder.of(LocalDate.now(FIXED), StrategyTicker.SOXL, OrderType.LIMIT,
                OrderDirection.SELL, 3, new BigDecimal("25.00"));
        CycleOrderStrategy.OrderPlan plan = new CycleOrderStrategy.OrderPlan(PlanState.NONE, List.of(sellOrder));
        when(planBuilder.build(eq(STRATEGY), eq(TRADING_ACCOUNT), eq(STRATEGY_CYCLE), any(), any()))
                .thenReturn(new StrategyOrderPlanBuilder.PlanResult(plan, null));

        NextOrdersPreview result = service.preview(STRATEGY.id(), ACCOUNT.userId());

        assertThat(result.skipReason()).isNull();
        assertThat(result.orders()).hasSize(1);
        assertThat(result.ledgerCheck()).isNull();
    }

    // 배치 통합 이후에도 이미 오늘 주문을 낸 경쟁 전략은 경쟁 순위에서 제외돼야 한다(계산은 더 하지만 결과는 불변)
 
    // previewBatch()의 사전계산 단계에서 대상 전략 자신의 build()가 한 번 실패해도(캐시 미스),
    // buildPreview 호출 전에 재시도해야 한다 — 재시도 없이 null을 그대로 넘기면 result.isSkip()에서 NPE.
    @Test
    void preview_retriesOwnPlanComputation_whenPrecomputeFailedForTargetStrategy() {
        when(strategyStore.findByAccountId(ACCOUNT.id())).thenReturn(List.of(STRATEGY));
        when(strategyCycleStore.findLatestByStrategyIds(List.of(STRATEGY.id())))
                .thenReturn(Map.of(STRATEGY.id(), STRATEGY_CYCLE));
        when(orderStore.findPlannedOrPlacedByCycleIdsAndDate(any(), any())).thenReturn(Map.of());

        CycleOrderStrategy.OrderPlan noOrderPlan = new CycleOrderStrategy.OrderPlan(PlanState.NONE, List.of());
        when(planBuilder.build(eq(STRATEGY), eq(TRADING_ACCOUNT), eq(STRATEGY_CYCLE), any(), any()))
                .thenThrow(new RuntimeException("일시적 계산 오류"))
                .thenReturn(new StrategyOrderPlanBuilder.PlanResult(noOrderPlan, null));

        NextOrdersPreview result = service.preview(STRATEGY.id(), ACCOUNT.userId());

        assertThat(result).isNotNull();
        assertThat(result.orders()).isEmpty();
        verify(planBuilder, times(2)).build(eq(STRATEGY), eq(TRADING_ACCOUNT), eq(STRATEGY_CYCLE), any(), any());
    }

    // 최종 리뷰 Finding 1 회귀 테스트 — previewBatch()의 사전계산 재시도 실패가 계좌 내 다른(형제)
    // 전략까지 전파돼 preview(단건) 호출 전체를 실패시키던 문제를 막는다. 형제 전략의 build()가
    // 사전계산·재시도 양쪽 모두 지속적으로 실패해도(thenReturn 없이 항상 throw), 대상 전략의
    // 정상 조회는 영향받지 않아야 한다.
    @Test
    void preview_isolatesTargetFromSiblingStrategyThatPersistentlyFailsComputation() {
        Strategy sibling = aStrategy().accountId(ACCOUNT.id()).ticker(StrategyTicker.TQQQ).build();
        StrategyCycle siblingCycle = aStrategyCycle()
                .strategyId(sibling.id())
                .strategyVersionId(UUID.randomUUID())
                .startAmount(new BigDecimal("1000.00"))
                .startDate(LocalDate.now(FIXED).minusDays(7))
                .build();

        when(strategyStore.findByAccountId(ACCOUNT.id())).thenReturn(List.of(STRATEGY, sibling));
        when(strategyCycleStore.findLatestByStrategyIds(List.of(STRATEGY.id(), sibling.id())))
                .thenReturn(Map.of(STRATEGY.id(), STRATEGY_CYCLE, sibling.id(), siblingCycle));

        PlannedOrder sellOrder = PlannedOrder.of(LocalDate.now(FIXED), StrategyTicker.SOXL, OrderType.LIMIT,
                OrderDirection.SELL, 3, new BigDecimal("25.00"));
        CycleOrderStrategy.OrderPlan targetPlan = new CycleOrderStrategy.OrderPlan(PlanState.NONE, List.of(sellOrder));
        when(planBuilder.build(eq(STRATEGY), eq(TRADING_ACCOUNT), eq(STRATEGY_CYCLE), any(), any()))
                .thenReturn(new StrategyOrderPlanBuilder.PlanResult(targetPlan, null));
        // 형제 전략은 사전계산·재시도 양쪽 모두 지속적으로 실패한다 — thenReturn 없이 항상 throw
        when(planBuilder.build(eq(sibling), eq(TRADING_ACCOUNT), eq(siblingCycle), any(), any()))
                .thenThrow(new RuntimeException("지속적 계산 오류"));

        NextOrdersPreview result = service.preview(STRATEGY.id(), ACCOUNT.userId());

        assertThat(result).isNotNull();
        assertThat(result.orders()).hasSize(1);
        // 형제 전략은 사전계산 1회 + 최종 루프 재시도 1회, 총 2회 시도된다
        verify(planBuilder, times(2)).build(eq(sibling), eq(TRADING_ACCOUNT), eq(siblingCycle), any(), any());
    }

    // 대상 전략 자체의 계산이 지속 실패하면 404(활성 사이클 없음)로 가리지 않고 원래 예외를 전파해야 한다
    // (증권사 조회 실패가 "사이클 없음"으로 오인되던 회귀 방지)
    @Test
    void preview_propagatesTargetComputationFailure_insteadOfNotFound() {
        when(strategyCycleStore.findLatestByStrategyIds(List.of(STRATEGY.id())))
                .thenReturn(Map.of(STRATEGY.id(), STRATEGY_CYCLE));
        IllegalStateException brokerFailure = new IllegalStateException("증권사 API 조회에 실패했습니다");
        when(planBuilder.build(eq(STRATEGY), eq(TRADING_ACCOUNT), eq(STRATEGY_CYCLE), any(), any()))
                .thenThrow(brokerFailure);

        assertThatThrownBy(() -> service.preview(STRATEGY.id(), ACCOUNT.userId()))
                .isSameAs(brokerFailure);
    }

    // 시작예정일 미도래 사이클 — TradingService.filterScheduledStart와 동일 기준으로 미리보기도 skip해야 함
    @Test
    void preview_returnsScheduledStartNotReached_whenCycleStartDateIsFuture() {
        // 다음 거래일 계산은 KST 04:30 이전엔 오늘, 이후엔 내일을 반환하므로 명확히 먼 미래로 고정해야
        // 테스트 실행 시각과 무관하게 항상 시작예정일 미도래로 판정된다
        StrategyCycle futureCycle = aStrategyCycle()
                .id(STRATEGY_CYCLE.id())
                .strategyId(STRATEGY.id())
                .strategyVersionId(STRATEGY_CYCLE.strategyVersionId())
                .startAmount(new BigDecimal("1000.00"))
                .startDate(LocalDate.now(FIXED).plusDays(30))
                .build();
        // preview()는 previewBatch()에 위임 — 배치 조회(findLatestByStrategyIds)로 사이클을 얻는다
        when(strategyCycleStore.findLatestByStrategyIds(List.of(STRATEGY.id())))
                .thenReturn(Map.of(STRATEGY.id(), futureCycle));

        NextOrdersPreview result = service.preview(STRATEGY.id(), ACCOUNT.userId());

        assertThat(result.skipReason()).isEqualTo(NextOrdersPreview.SkipReason.SCHEDULED_START_NOT_REACHED);
        assertThat(result.orders()).isEmpty();
        verify(planBuilder, never()).build(any(), any(), any(), any(), any());
    }

    // 다음 거래일 휴장 — 그다음 개장일 기준으로 당일 주문·PLANNED 합계·계획을 계산하고 브로커 경고도 붙인다
    @Test
    void preview_computesNextOpenDatePlan_whenNextTradeDateClosed() {
        when(marketCalendarPort.isMarketOpen(any())).thenReturn(false, true); // 다음 거래일 휴장, 그다음 날 개장
        stubPlan(STRATEGY, STRATEGY_CYCLE, buyOrder(StrategyTicker.SOXL, 8, "38.04"));
        when(marginPort.getUsdBuyableAmount(TRADING_ACCOUNT.brokerRef())).thenReturn(new BigDecimal("300.00"));

        NextOrdersPreview result = service.preview(STRATEGY.id(), ACCOUNT.userId());

        ArgumentCaptor<LocalDate> dates = ArgumentCaptor.forClass(LocalDate.class);
        verify(marketCalendarPort, times(2)).isMarketOpen(dates.capture());
        LocalDate closedDate = dates.getAllValues().get(0);
        LocalDate openDate = dates.getAllValues().get(1);
        assertThat(openDate).isEqualTo(closedDate.plusDays(1));
        assertThat(result.tradeDate()).isEqualTo(openDate);
        assertThat(result.marketClosedToday()).isTrue();
        assertThat(result.skipReason()).isNull();
        assertThat(result.orders()).hasSize(1);
        verify(planBuilder).build(eq(STRATEGY), eq(TRADING_ACCOUNT), eq(STRATEGY_CYCLE), eq(openDate), any());
        verify(orderStore).findPlannedOrPlacedByCycleIdsAndDate(any(), eq(openDate));
        verify(orderStore).sumPlannedBuyByAccountAndDate(any(), eq(openDate));
        assertThat(result.accountCashCheck().sufficient()).isFalse();
    }

    // 개장일이면 marketClosedToday=false, tradeDate는 다음 거래일 그대로
    @Test
    void preview_marketClosedTodayFalse_whenNextTradeDateOpen() {
        stubPlan(STRATEGY, STRATEGY_CYCLE);

        NextOrdersPreview result = service.preview(STRATEGY.id(), ACCOUNT.userId());

        assertThat(result.marketClosedToday()).isFalse();
        verify(marketCalendarPort, times(1)).isMarketOpen(result.tradeDate());
    }

    // 탐색 범위 안에 개장일이 없으면(캘린더 미적재) MARKET_CLOSED skip — 브로커·plan 호출 없음
    @Test
    void preview_returnsMarketClosed_withoutPlanOrBrokerCalls_whenNoOpenDateWithinLookahead() {
        when(marketCalendarPort.isMarketOpen(any())).thenReturn(false);

        NextOrdersPreview result = service.preview(STRATEGY.id(), ACCOUNT.userId());

        assertThat(result.skipReason()).isEqualTo(SkipReason.MARKET_CLOSED);
        assertThat(result.orders()).isEmpty();
        verify(planBuilder, never()).build(any(), any(), any(), any(), any());
        verifyNoInteractions(priceFetcher);
        verify(marketCalendarPort, times(10)).isMarketOpen(any()); // 탐색 상한에서 멈춘다
    }

    // 개장일 — 기존 동작 유지(plan 계산 진행, skip 없음)
    @Test
    void preview_computesPlan_whenMarketOpen() {
        stubPlan(STRATEGY, STRATEGY_CYCLE);

        NextOrdersPreview result = service.preview(STRATEGY.id(), ACCOUNT.userId());

        assertThat(result.skipReason()).isNull();
        verify(planBuilder).build(eq(STRATEGY), eq(TRADING_ACCOUNT), eq(STRATEGY_CYCLE), any(), any());
    }

    // 다전략 배치에서도 개장일 탐색은 1회, 개장일이 없으면 저장된 SELL이 있어도 브로커 경고 조회는 없다
    @Test
    void previewBatch_noOpenDate_searchesCalendarOnce_andSkipsBrokerWarnings_evenWithStoredSell() {
        Strategy sibling = aStrategy().accountId(ACCOUNT.id()).build();
        StrategyCycle siblingCycle = aStrategyCycle()
                .strategyId(sibling.id())
                .strategyVersionId(UUID.randomUUID())
                .startAmount(new BigDecimal("1000.00"))
                .startDate(LocalDate.now(FIXED).minusDays(7))
                .build();
        when(strategyStore.findByAccountId(ACCOUNT.id())).thenReturn(List.of(STRATEGY, sibling));
        when(strategyCycleStore.findLatestByStrategyIds(List.of(STRATEGY.id(), sibling.id())))
                .thenReturn(Map.of(STRATEGY.id(), STRATEGY_CYCLE, sibling.id(), siblingCycle));
        Order storedSell = Order.fromPlanned(sellOrder(StrategyTicker.SOXL, 3, "40.00"), null, null);
        when(orderStore.findPlannedOrPlacedByCycleIdsAndDate(any(), any())).thenReturn(Map.of(STRATEGY_CYCLE.id(), List.of(storedSell)));
        when(orderStore.sumPlannedBuyByAccountAndDate(any(), any())).thenReturn(new BigDecimal("100"));
        when(marketCalendarPort.isMarketOpen(any())).thenReturn(false);

        Map<UUID, NextOrdersPreview> result = service.previewBatch(ACCOUNT.id(), ACCOUNT.userId());

        assertThat(result.values()).extracting(NextOrdersPreview::skipReason).containsOnly(SkipReason.MARKET_CLOSED);
        assertThat(result.values()).allSatisfy(p -> {
            assertThat(p.accountHoldingsCheck()).isNull();
            assertThat(p.accountCashCheck()).isNull();
        });
        verify(marketCalendarPort, times(10)).isMarketOpen(any());
        verifyNoInteractions(sellableQuantityPort, marginPort);
    }

    // 종료된 사이클은 휴장이어도 CYCLE_ENDED 유지
    @Test
    void preview_cycleEnded_takesPrecedenceOverMarketClosed() {
        StrategyCycle ended = aStrategyCycle()
                .id(STRATEGY_CYCLE.id())
                .strategyId(STRATEGY.id())
                .strategyVersionId(STRATEGY_CYCLE.strategyVersionId())
                .startAmount(new BigDecimal("1000.00"))
                .startDate(LocalDate.now(FIXED).minusDays(7))
                .endDate(LocalDate.now(FIXED).minusDays(1))
                .build();
        when(strategyCycleStore.findLatestByStrategyIds(List.of(STRATEGY.id()))).thenReturn(Map.of(STRATEGY.id(), ended));
        when(marketCalendarPort.isMarketOpen(any())).thenReturn(false);

        assertThat(service.preview(STRATEGY.id(), ACCOUNT.userId()).skipReason()).isEqualTo(SkipReason.CYCLE_ENDED);
    }

    @Test
    void preview_returnsSkip_whenPlanBuilderSkips() {
        when(planBuilder.build(eq(STRATEGY), eq(TRADING_ACCOUNT), eq(STRATEGY_CYCLE), any(), any()))
                .thenReturn(new StrategyOrderPlanBuilder.PlanResult(null, SkipReason.NO_CYCLE_HISTORY));

        NextOrdersPreview result = service.preview(STRATEGY.id(), ACCOUNT.userId());

        assertThat(result.skipReason()).isEqualTo(SkipReason.NO_CYCLE_HISTORY);
        assertThat(result.orders()).isEmpty();
        assertThat(result.ledgerCheck()).isNull();
    }

    @Test
    void preview_throwsSecurityException_whenNotOwner() {
        UUID otherId = UUID.randomUUID();
        when(accountPort.requireOwnedAccount(ACCOUNT.id(), otherId)).thenThrow(new SecurityException());

        assertThatThrownBy(() -> service.preview(STRATEGY.id(), otherId))
                .isInstanceOf(SecurityException.class);
    }

    @Test
    void preview_throwsNoSuchElementException_whenStrategyNotFound() {
        UUID unknownId = UUID.randomUUID();
        when(strategyStore.findByIdOrThrow(unknownId))
                .thenThrow(new NoSuchElementException("전략 없음: " + unknownId));

        assertThatThrownBy(() -> service.preview(unknownId, ACCOUNT.userId()))
                .isInstanceOf(NoSuchElementException.class);
    }

    @Test
    void previewBatch_returnsPreviewPerStrategy_keyedByStrategyId() {
        PlannedOrder sellOrder = PlannedOrder.of(LocalDate.now(FIXED), StrategyTicker.SOXL, OrderType.LIMIT,
                OrderDirection.SELL, 3, new BigDecimal("25.00"));
        CycleOrderStrategy.OrderPlan plan = new CycleOrderStrategy.OrderPlan(PlanState.NONE, List.of(sellOrder));
        when(strategyStore.findByAccountId(ACCOUNT.id())).thenReturn(List.of(STRATEGY));
        when(planBuilder.build(eq(STRATEGY), eq(TRADING_ACCOUNT), eq(STRATEGY_CYCLE), any(), any()))
                .thenReturn(new StrategyOrderPlanBuilder.PlanResult(plan, null));

        Map<UUID, NextOrdersPreview> result = service.previewBatch(ACCOUNT.id(), ACCOUNT.userId());

        assertThat(result).containsOnlyKeys(STRATEGY.id());
        assertThat(result.get(STRATEGY.id()).orders()).hasSize(1);
    }

    @Test
    void previewBatchForOwner_usesAccountOwner_andReturnsProjection() {
        PlannedOrder sellOrder = PlannedOrder.of(LocalDate.now(FIXED), StrategyTicker.SOXL, OrderType.LIMIT,
                OrderDirection.SELL, 3, new BigDecimal("25.00"));
        CycleOrderStrategy.OrderPlan plan = new CycleOrderStrategy.OrderPlan(PlanState.NONE, List.of(sellOrder));
        when(accountPort.findByIdOrThrow(ACCOUNT.id())).thenReturn(ACCOUNT);
        when(strategyStore.findByAccountId(ACCOUNT.id())).thenReturn(List.of(STRATEGY));
        when(planBuilder.build(eq(STRATEGY), eq(TRADING_ACCOUNT), eq(STRATEGY_CYCLE), any(), any()))
                .thenReturn(new StrategyOrderPlanBuilder.PlanResult(plan, null));

        TradingPreviewService.OwnerPreviews result = service.previewBatchForOwner(ACCOUNT.id());

        // 소유자 id로 previewBatch와 같은 소유권 검증을 거친다 — 화면 미리보기와 같은 판정
        verify(accountPort).requireOwnedAccount(ACCOUNT.id(), ACCOUNT.userId());
        assertThat(result.account()).isEqualTo(TRADING_ACCOUNT);
        assertThat(result.previews()).containsOnlyKeys(STRATEGY.id());
    }

    @Test
    void previewBatch_skips_archived() {
        Strategy archived = aStrategy()
                .accountId(ACCOUNT.id())
                .status(StrategyStatus.ARCHIVED)
                .ticker(StrategyTicker.TQQQ)
                .build();
        PlannedOrder sellOrder = PlannedOrder.of(LocalDate.now(FIXED), StrategyTicker.SOXL, OrderType.LIMIT,
                OrderDirection.SELL, 3, new BigDecimal("25.00"));
        when(strategyStore.findByAccountId(ACCOUNT.id())).thenReturn(List.of(STRATEGY, archived));
        when(planBuilder.build(eq(STRATEGY), eq(TRADING_ACCOUNT), eq(STRATEGY_CYCLE), any(), any()))
                .thenReturn(new StrategyOrderPlanBuilder.PlanResult(new CycleOrderStrategy.OrderPlan(PlanState.NONE, List.of(sellOrder)), null));

        assertThat(service.previewBatch(ACCOUNT.id(), ACCOUNT.userId())).containsOnlyKeys(STRATEGY.id());
    }

    @Test
    void previewBatch_omitsStrategy_whenNoCycleHistory() {
        when(strategyStore.findByAccountId(ACCOUNT.id())).thenReturn(List.of(STRATEGY));
        when(strategyCycleStore.findLatestByStrategyIds(List.of(STRATEGY.id()))).thenReturn(Map.of());

        Map<UUID, NextOrdersPreview> result = service.previewBatch(ACCOUNT.id(), ACCOUNT.userId());

        assertThat(result).isEmpty();
    }

    @Test
    void previewBatch_fetchesPrevClosesOnceInBulk_andPassesCacheToPlanBuilder() {
        PlannedOrder sellOrder = PlannedOrder.of(LocalDate.now(FIXED), StrategyTicker.SOXL, OrderType.LIMIT,
                OrderDirection.SELL, 3, new BigDecimal("25.00"));
        CycleOrderStrategy.OrderPlan plan = new CycleOrderStrategy.OrderPlan(PlanState.NONE, List.of(sellOrder));
        when(strategyStore.findByAccountId(ACCOUNT.id())).thenReturn(List.of(STRATEGY));
        Map<StrategyTicker, BigDecimal> prevCloseCache = Map.of(StrategyTicker.SOXL, new BigDecimal("22.00"));
        when(priceFetcher.fetchPrevCloses(List.of(StrategyTicker.SOXL))).thenReturn(prevCloseCache);
        when(planBuilder.build(eq(STRATEGY), eq(TRADING_ACCOUNT), eq(STRATEGY_CYCLE), any(), eq(prevCloseCache)))
                .thenReturn(new StrategyOrderPlanBuilder.PlanResult(plan, null));

        service.previewBatch(ACCOUNT.id(), ACCOUNT.userId());

        verify(priceFetcher, times(1)).fetchPrevCloses(List.of(StrategyTicker.SOXL));
        verify(planBuilder).build(eq(STRATEGY), eq(TRADING_ACCOUNT), eq(STRATEGY_CYCLE), any(), eq(prevCloseCache));
    }

    // 회귀 테스트 — accountId+today로만 결정되는 계좌 전체 당일 PLANNED BUY 합계 조회가
    // 대상 전략 개수만큼 반복 실행되지 않고 previewBatch()에서 1회만 조회돼야 한다
    @Test
    void previewBatch_callsSumPlannedBuyByAccountAndDateOnce_regardlessOfStrategyCount() {
        Strategy s1 = aStrategy().accountId(ACCOUNT.id()).build();
        Strategy s2 = aStrategy().accountId(ACCOUNT.id()).ticker(StrategyTicker.TQQQ).build();
        List<Strategy> strategies = List.of(s1, s2);
        when(strategyStore.findByAccountId(ACCOUNT.id())).thenReturn(strategies);

        Map<UUID, StrategyCycle> cyclesById = new HashMap<>();
        for (Strategy s : strategies) {
            // startDate는 과거로 고정 — LocalDate.now(FIXED)면 KST 00:00~04:30 사이 실행 시 다음 거래일 계산이
            // 오늘 날짜를 반환해 SCHEDULED_START_NOT_REACHED skip과 경합하는 flaky 테스트가 됨 (58번째 줄 주석 참고)
            StrategyCycle cycle = aStrategyCycle()
                    .strategyId(s.id())
                    .strategyVersionId(UUID.randomUUID())
                    .startAmount(new BigDecimal("1000.00"))
                    .startDate(LocalDate.now(FIXED).minusDays(1))
                    .build();
            cyclesById.put(s.id(), cycle);
            PlannedOrder sellOrder = PlannedOrder.of(LocalDate.now(FIXED), s.ticker(), OrderType.LIMIT,
                    OrderDirection.SELL, 3, new BigDecimal("25.00"));
            CycleOrderStrategy.OrderPlan plan = new CycleOrderStrategy.OrderPlan(PlanState.NONE, List.of(sellOrder));
            when(planBuilder.build(eq(s), eq(TRADING_ACCOUNT), eq(cycle), any(), any()))
                    .thenReturn(new StrategyOrderPlanBuilder.PlanResult(plan, null));
        }
        when(strategyCycleStore.findLatestByStrategyIds(List.of(s1.id(), s2.id()))).thenReturn(cyclesById);

        service.previewBatch(ACCOUNT.id(), ACCOUNT.userId());

        verify(orderStore, times(1)).sumPlannedBuyByAccountAndDate(eq(ACCOUNT.id()), any());
    }

    @Test
    void previewBatch_throwsSecurityException_whenNotOwner() {
        UUID otherId = UUID.randomUUID();
        when(accountPort.requireOwnedAccount(ACCOUNT.id(), otherId)).thenThrow(new SecurityException());

        assertThatThrownBy(() -> service.previewBatch(ACCOUNT.id(), otherId))
                .isInstanceOf(SecurityException.class);
    }

    // 회귀 테스트 — 전략별 계산은 1회로 캐싱돼 전략당 정확히 1회씩, 총 N회만 호출돼야 한다
    @Test
    void previewBatch_callsPlanBuilderBuildOncePerStrategy() {
        Strategy s1 = aStrategy().accountId(ACCOUNT.id()).build();
        Strategy s2 = aStrategy().accountId(ACCOUNT.id()).ticker(StrategyTicker.TQQQ).build();
        Strategy s3 = aStrategy().accountId(ACCOUNT.id()).build();
        List<Strategy> strategies = List.of(s1, s2, s3);
        when(strategyStore.findByAccountId(ACCOUNT.id())).thenReturn(strategies);

        Map<UUID, StrategyCycle> cycles = new HashMap<>();
        for (Strategy s : strategies) {
            // startDate는 과거로 고정 — 위 previewBatch_callsSumPlannedBuyByAccountAndDateOnce...와 동일한 이유
            StrategyCycle cycle = aStrategyCycle()
                    .strategyId(s.id())
                    .strategyVersionId(UUID.randomUUID())
                    .startAmount(new BigDecimal("1000.00"))
                    .startDate(LocalDate.now(FIXED).minusDays(1))
                    .build();
            cycles.put(s.id(), cycle);

            PlannedOrder buy = PlannedOrder.of(LocalDate.now(FIXED), s.ticker(), OrderType.LOC,
                    OrderDirection.BUY, 1, new BigDecimal("10.00"));
            CycleOrderStrategy.OrderPlan plan = new CycleOrderStrategy.OrderPlan(PlanState.NONE, List.of(buy));
            when(planBuilder.build(eq(s), eq(TRADING_ACCOUNT), eq(cycle), any(), any()))
                    .thenReturn(new StrategyOrderPlanBuilder.PlanResult(plan, null));
        }
        when(strategyCycleStore.findLatestByStrategyIds(List.of(s1.id(), s2.id(), s3.id()))).thenReturn(cycles);

        TradingPreviewService realService = service;

        realService.previewBatch(ACCOUNT.id(), ACCOUNT.userId());

        for (Strategy s : strategies) {
            verify(planBuilder, times(1)).build(eq(s), eq(TRADING_ACCOUNT), eq(cycles.get(s.id())), any(), any());
        }
    }

    // 원장 잔여(177.61)보다 BUY 필요액(304.32)이 크면 경고 — 배치와 같은 StrategyLedgerBudget 호출 결과를 그대로 노출
    @Test
    void privacyOverLedgerShowsInsufficient() {
        PlannedOrder buy = PlannedOrder.of(LocalDate.now(FIXED), StrategyTicker.SOXL, OrderType.LOC,
                OrderDirection.BUY, 8, new BigDecimal("38.04"));
        when(planBuilder.build(eq(STRATEGY), eq(TRADING_ACCOUNT), eq(STRATEGY_CYCLE), any(), any()))
                .thenReturn(new StrategyOrderPlanBuilder.PlanResult(new CycleOrderStrategy.OrderPlan(PlanState.NONE, List.of(buy)), null));
        // 배치 조회한 사이클 최신 포지션과 이미 로드한 당일 주문(없음)이 그대로 원장 계산에 넘어가야 한다
        CyclePosition latest = mock(CyclePosition.class);
        doReturn(Map.of(STRATEGY_CYCLE.id(), latest)).when(cyclePositionStore).findLatestByCycleIds(any());
        when(ledgerBudget.remaining(eq(STRATEGY_CYCLE), eq(Optional.of(latest)), eq(List.of()), any())).thenReturn(new BigDecimal("177.61"));
        when(ledgerBudget.fit(eq(StrategyType.INFINITE), eq(List.of(buy)), eq(new BigDecimal("177.61"))))
                .thenReturn(new StrategyLedgerBudget.LedgerFit(List.of(), new BigDecimal("304.32"), false, true));

        NextOrdersPreview result = service.preview(STRATEGY.id(), ACCOUNT.userId());

        assertThat(result.ledgerCheck().sufficient()).isFalse();
        assertThat(result.ledgerCheck().requiredBuyUsd()).isEqualByComparingTo("304.32");
        assertThat(result.ledgerCheck().remainingLedger()).isEqualByComparingTo("177.61");
        // 전략별 개별 조회 없이 배치 조회 결과만 쓴다
        verify(cyclePositionStore, never()).findLatestOne(any());
        verify(orderStore, never()).findPlannedOrPlacedByCycleAndDate(any(), any());
    }

    // 이미 저장된 BUY 슬롯은 신규 필요액에서 제외해 원장 잔여(이미 차감됨)와 이중 계산하지 않는다
    @Test
    void alreadyPlacedBuyIsNotCountedAgain() {
        PlannedOrder buy = PlannedOrder.of(LocalDate.now(FIXED), StrategyTicker.SOXL, OrderType.LOC,
                OrderDirection.BUY, 1, new BigDecimal("10.00"));
        Order existing = Order.fromPlanned(buy, null, null);
        when(orderStore.findPlannedOrPlacedByCycleIdsAndDate(any(), any())).thenReturn(Map.of(STRATEGY_CYCLE.id(), List.of(existing)));
        when(planBuilder.build(eq(STRATEGY), eq(TRADING_ACCOUNT), eq(STRATEGY_CYCLE), any(), any()))
                .thenReturn(new StrategyOrderPlanBuilder.PlanResult(new CycleOrderStrategy.OrderPlan(PlanState.NONE, List.of(buy)), null));

        assertThat(service.preview(STRATEGY.id(), ACCOUNT.userId()).ledgerCheck()).isNull();
        verify(ledgerBudget, never()).fit(any(), any(), any());
    }

    // 병합 매수가 접수된 뒤 가격이 올라 평단·별지점 매수로 갈라져도 신규 필요액으로 세지 않는다
    @Test
    void 병합_매수가_접수됐으면_갈라진_매수를_신규로_세지_않는다() {
        PlannedOrder merged = PlannedOrder.of(LocalDate.now(FIXED), StrategyTicker.SOXL, OrderType.LOC, OrderDirection.BUY, 4, new BigDecimal("10.00"), "INFINITE_EARLY_MERGED_BUY");
        when(orderStore.findPlannedOrPlacedByCycleIdsAndDate(any(), any()))
                .thenReturn(Map.of(STRATEGY_CYCLE.id(), List.of(Order.fromPlanned(merged, null, null))));
        when(planBuilder.build(eq(STRATEGY), eq(TRADING_ACCOUNT), eq(STRATEGY_CYCLE), any(), any()))
                .thenReturn(new StrategyOrderPlanBuilder.PlanResult(new CycleOrderStrategy.OrderPlan(PlanState.NONE, List.of(
                        merged.withPrice(new BigDecimal("12.00")).withQuantity(2).withLeg("INFINITE_EARLY_AVG_BUY"),
                        merged.withPrice(new BigDecimal("13.00")).withQuantity(2).withLeg("INFINITE_EARLY_REF_BUY"))), null));

        assertThat(service.preview(STRATEGY.id(), ACCOUNT.userId()).ledgerCheck()).isNull();
        verify(ledgerBudget, never()).fit(any(), any(), any());
    }

    // 접수 뒤 취소한 VR 단은 다른 단이 열려 있으면 신규 필요액으로 세지 않는다(배치와 같은 판정)
    @Test
    void VR_취소한_단을_신규로_세지_않는다() {
        Strategy vr = aStrategy().accountId(ACCOUNT.id()).type(StrategyType.VR).ticker(StrategyTicker.TQQQ).build();
        StrategyCycle cycle = aStrategyCycle().strategyId(vr.id()).strategyVersionId(UUID.randomUUID())
                .startAmount(new BigDecimal("1000.00")).startDate(LocalDate.now(FIXED).minusDays(7)).build();
        when(strategyStore.findByIdOrThrow(vr.id())).thenReturn(vr);
        when(strategyStore.findByAccountId(ACCOUNT.id())).thenReturn(List.of(vr));
        when(strategyCycleStore.findLatestByStrategyIds(List.of(vr.id()))).thenReturn(Map.of(vr.id(), cycle));
        PlannedOrder rung1 = PlannedOrder.of(LocalDate.now(FIXED), StrategyTicker.TQQQ, OrderType.LIMIT, OrderDirection.BUY, 1,
                new BigDecimal("85.00"), OrderTiming.AT_OPEN, "VR_BUY_01");
        PlannedOrder rung2 = rung1.withPrice(new BigDecimal("77.27")).withLeg("VR_BUY_02");
        VrPosition position = new VrPosition(new AccountBalance(10, new BigDecimal("100.00"), new BigDecimal("1000.00")),
                new BigDecimal("1000.00"), new BigDecimal("15.00"), new BigDecimal("750.00"), BigDecimal.ZERO);
        when(orderStore.findPlannedOrPlacedByCycleIdsAndDate(any(), any()))
                .thenReturn(Map.of(cycle.id(), List.of(Order.fromPlanned(rung2, null, null))));
        when(ledgerBudget.unreportedCancelledBuys(eq(cycle), any())).thenReturn(List.of(Order.fromPlanned(rung1, null, null)));
        when(planBuilder.build(eq(vr), any(), eq(cycle), any(), any())).thenReturn(new StrategyOrderPlanBuilder.PlanResult(
                new CycleOrderStrategy.OrderPlan(position, List.of(rung1, rung2)), null));

        assertThat(service.preview(vr.id(), ACCOUNT.userId()).ledgerCheck()).isNull();
    }

    static final Strategy STOCK_DCA = aStrategy()
            .accountId(ACCOUNT.id())
            .type(StrategyType.DCA)
            .ticker(StrategyTicker.UPRO)
            .build();
    static final StrategyCycle DCA_CYCLE = aStrategyCycle()
            .strategyId(STOCK_DCA.id())
            .strategyVersionId(UUID.randomUUID())
            .startAmount(BigDecimal.ZERO)
            .startDate(LocalDate.now(FIXED).minusDays(7))
            .build();
    static final String DCA_KEY = "11111111-1111-1111-1111-111111111111";

    private void stubDcaAccount() {
        when(strategyStore.findByIdOrThrow(STOCK_DCA.id())).thenReturn(STOCK_DCA);
        when(strategyStore.findByAccountId(ACCOUNT.id())).thenReturn(List.of(STOCK_DCA));
        when(strategyCycleStore.findLatestByStrategyIds(List.of(STOCK_DCA.id()))).thenReturn(Map.of(STOCK_DCA.id(), DCA_CYCLE));
    }

    @Test
    void DCA_주식_전략도_프리뷰에_포함() {
        stubDcaAccount();
        PlannedOrder dcaBuy = PlannedOrder.of(LocalDate.now(FIXED), StrategyTicker.UPRO, OrderType.MOC, OrderDirection.BUY, 3,
                new BigDecimal("91.48"), OrderTiming.AT_CLOSE, "DCA_" + DCA_KEY);
        when(planBuilder.build(eq(STOCK_DCA), eq(TRADING_ACCOUNT), eq(DCA_CYCLE), any(), any()))
                .thenReturn(new StrategyOrderPlanBuilder.PlanResult(new CycleOrderStrategy.OrderPlan(PlanState.NONE, List.of(dcaBuy)), null));

        NextOrdersPreview result = service.preview(STOCK_DCA.id(), ACCOUNT.userId());

        assertThat(result.skipReason()).isNull();
        assertThat(result.orders()).containsExactly(dcaBuy);
    }

    @Test
    void 프리뷰는_DCA_이력을_쓰지_않는다() {
        // 실제 planBuilder → CycleOrderComputer → DcaPlanInputCollector → DCA 커널 경로. 수집기는 이력 기록 의존이 없고,
        // 판정 완료 여부 조회(find)만 읽는다 — insertIfAbsent(기록)는 한 번도 호출되지 않아야 한다
        stubDcaAccount();
        LocalDate usSession = LocalDate.of(2026, 1, 6); // 다음 거래일 1/7의 미국 세션
        var calendar = mock(MarketCalendarPort.class);
        when(calendar.usSessionDateOf(any())).thenReturn(usSession);
        when(calendar.isUsSessionOpen(any())).thenReturn(true);
        var marketData = mock(MarketDataClient.class);
        when(marketData.dailyCandles(eq("UPRO"), any())).thenReturn(List.of(
                new BrokerCandle(usSession.minusDays(1), null, null, null, new BigDecimal("87.12"), 0)));
        var dcaStrategyStore = mock(StrategyStore.class);
        when(dcaStrategyStore.findActiveDcaConfig(STOCK_DCA.id())).thenReturn(Optional.of(TradingFixtures.dcaConfig(
                TradingFixtures.stockDcaRule(DCA_KEY, OrderDirection.BUY, "300", OrderType.MOC))));
        var executionPort = mock(DcaExecutionStore.class);
        var dcaLedgerBudget = mock(StrategyLedgerBudget.class);
        when(dcaLedgerBudget.remaining(any(), any())).thenReturn(new BigDecimal("100000"));
        DcaPlanInputCollector collector = new DcaPlanInputCollector(calendar, marketData,
                mock(FearGreedIndexPort.class), orderStore, dcaStrategyStore, executionPort,
                dcaLedgerBudget);
        var strategies = new CycleOrderStrategies(
                List.of(new DcaCycleOrderStrategy()));
        var balanceLoader = mock(TradingBalanceLoader.class);
        when(balanceLoader.tryLoadBalance(STOCK_DCA)).thenReturn(new TradingBalanceLoader.BalanceLoad(
                new AccountBalance(0, null, BigDecimal.ZERO), null));
        StrategyOrderPlanBuilder realBuilder = new StrategyOrderPlanBuilder(balanceLoader, null, null,
                TestCycleOrderComputers.create(strategies, null, null, null, orderStore, mock(com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient.class), mock(com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort.class)), null, orderStore, collector);
        TradingPreviewService wired = new TradingPreviewService(accountPort, strategyStore, strategyCycleStore, orderStore, cyclePositionStore, splitStore, realBuilder, strategies,
                ledgerBudget, priceFetcher, marginPort, sellableQuantityPort, marketCalendarPort, FIXED);

        NextOrdersPreview result = wired.preview(STOCK_DCA.id(), ACCOUNT.userId());

        assertThat(result.orders()).extracting(PlannedOrder::orderLeg).containsExactly("DCA_" + DCA_KEY);
        verify(executionPort, never()).insertIfAbsent(any());
    }

    // ===== 계좌 주문가능 USD 경고(accountCashCheck) =====

    private static PlannedOrder buyOrder(StrategyTicker ticker, int qty, String price) {
        return PlannedOrder.of(LocalDate.now(FIXED), ticker, OrderType.LOC, OrderDirection.BUY, qty, new BigDecimal(price));
    }

    private void stubPlan(Strategy strategy, StrategyCycle cycle, PlannedOrder... orders) {
        when(planBuilder.build(eq(strategy), eq(TRADING_ACCOUNT), eq(cycle), any(), any()))
                .thenReturn(new StrategyOrderPlanBuilder.PlanResult(new CycleOrderStrategy.OrderPlan(PlanState.NONE, List.of(orders)), null));
    }

    @Test
    void accountCashCheck_insufficient_whenAvailableBelowRequired() {
        stubPlan(STRATEGY, STRATEGY_CYCLE, buyOrder(StrategyTicker.SOXL, 8, "38.04")); // 304.32
        when(marginPort.getUsdBuyableAmount(TRADING_ACCOUNT.brokerRef())).thenReturn(new BigDecimal("300.00"));

        NextOrdersPreview result = service.preview(STRATEGY.id(), ACCOUNT.userId());

        assertThat(result.accountCashCheck().sufficient()).isFalse();
        assertThat(result.accountCashCheck().availableUsd()).isEqualByComparingTo("300.00");
        assertThat(result.accountCashCheck().requiredBuyUsd()).isEqualByComparingTo("304.32");
        assertThat(result.accountCashCheck().correctionBuyUsd()).isEqualByComparingTo("0"); // 보정 주문 없음
    }

    @Test
    void accountCashCheck_correctionBuyUsd_sumsOnlyCorrectionLegs() {
        stubPlan(STRATEGY, STRATEGY_CYCLE,
                PlannedOrder.of(LocalDate.now(FIXED), StrategyTicker.SOXL, OrderType.LOC, OrderDirection.BUY, 5, new BigDecimal("40.00"), "INFINITE_EARLY_AVG_BUY"), // 200.00
                PlannedOrder.of(LocalDate.now(FIXED), StrategyTicker.SOXL, OrderType.LOC, OrderDirection.BUY, 1, new BigDecimal("35.00"), "INFINITE_CORRECTION_01"), // 35.00
                PlannedOrder.of(LocalDate.now(FIXED), StrategyTicker.SOXL, OrderType.LOC, OrderDirection.BUY, 1, new BigDecimal("30.00"), "INFINITE_CORRECTION_02")); // 30.00
        when(marginPort.getUsdBuyableAmount(TRADING_ACCOUNT.brokerRef())).thenReturn(new BigDecimal("210.00"));

        NextOrdersPreview result = service.preview(STRATEGY.id(), ACCOUNT.userId());

        assertThat(result.accountCashCheck().requiredBuyUsd()).isEqualByComparingTo("265.00");
        assertThat(result.accountCashCheck().correctionBuyUsd()).isEqualByComparingTo("65.00");
        assertThat(result.accountCashCheck().sufficient()).isFalse();
    }

    @Test
    void accountCashCheck_sufficient_whenAvailableCoversRequired() {
        stubPlan(STRATEGY, STRATEGY_CYCLE, buyOrder(StrategyTicker.SOXL, 8, "38.04"));
        when(marginPort.getUsdBuyableAmount(TRADING_ACCOUNT.brokerRef())).thenReturn(new BigDecimal("304.32"));

        NextOrdersPreview result = service.preview(STRATEGY.id(), ACCOUNT.userId());

        assertThat(result.accountCashCheck().sufficient()).isTrue();
    }

    @Test
    void accountCashCheck_isNull_whenMarginPortThrows() {
        stubPlan(STRATEGY, STRATEGY_CYCLE, buyOrder(StrategyTicker.SOXL, 8, "38.04"));
        when(marginPort.getUsdBuyableAmount(any())).thenThrow(new IllegalStateException("증권사 오류"));

        NextOrdersPreview result = service.preview(STRATEGY.id(), ACCOUNT.userId());

        assertThat(result.accountCashCheck()).isNull();
        assertThat(result.orders()).hasSize(1); // preview 자체는 정상
    }

    @Test
    void accountCashCheck_isNull_andMarginNotCalled_whenNoBuyRequired() {
        stubPlan(STRATEGY, STRATEGY_CYCLE); // 주문 없음, PLANNED 합도 0

        NextOrdersPreview result = service.preview(STRATEGY.id(), ACCOUNT.userId());

        assertThat(result.accountCashCheck()).isNull();
        verifyNoInteractions(marginPort);
    }

    @Test
    void accountCashCheck_isNull_andMarginNotCalled_forMockAccount() {
        Account mock = anAccount().nickname("모의").accountNo("123").broker(Broker.MOCK).build();
        Strategy mockStrategy = aStrategy().accountId(mock.id()).build();
        StrategyCycle mockCycle = aStrategyCycle()
                .strategyId(mockStrategy.id())
                .strategyVersionId(UUID.randomUUID())
                .startAmount(new BigDecimal("1000.00"))
                .startDate(LocalDate.now(FIXED).minusDays(7))
                .build();
        when(accountPort.requireOwnedAccount(mock.id(), mock.userId())).thenReturn(mock);
        when(strategyStore.findByAccountId(mock.id())).thenReturn(List.of(mockStrategy));
        when(strategyCycleStore.findLatestByStrategyIds(List.of(mockStrategy.id()))).thenReturn(Map.of(mockStrategy.id(), mockCycle));
        when(planBuilder.build(eq(mockStrategy), any(), eq(mockCycle), any(), any()))
                .thenReturn(new StrategyOrderPlanBuilder.PlanResult(
                        new CycleOrderStrategy.OrderPlan(PlanState.NONE, List.of(buyOrder(StrategyTicker.SOXL, 8, "38.04"))), null));

        Map<UUID, NextOrdersPreview> result = service.previewBatch(mock.id(), mock.userId());

        assertThat(result.get(mockStrategy.id()).accountCashCheck()).isNull();
        verifyNoInteractions(marginPort);
    }

    @Test
    void accountCashCheck_callsMarginOnce_andSumsBothStrategiesAndPlannedBuy() {
        Strategy sibling = aStrategy().accountId(ACCOUNT.id()).ticker(StrategyTicker.TQQQ).build();
        StrategyCycle siblingCycle = aStrategyCycle()
                .strategyId(sibling.id())
                .strategyVersionId(UUID.randomUUID())
                .startAmount(new BigDecimal("1000.00"))
                .startDate(LocalDate.now(FIXED).minusDays(7))
                .build();
        when(strategyStore.findByAccountId(ACCOUNT.id())).thenReturn(List.of(STRATEGY, sibling));
        when(strategyCycleStore.findLatestByStrategyIds(List.of(STRATEGY.id(), sibling.id())))
                .thenReturn(Map.of(STRATEGY.id(), STRATEGY_CYCLE, sibling.id(), siblingCycle));
        stubPlan(STRATEGY, STRATEGY_CYCLE, buyOrder(StrategyTicker.SOXL, 8, "38.04")); // 304.32
        stubPlan(sibling, siblingCycle, buyOrder(StrategyTicker.TQQQ, 2, "10.00"));    // 20.00
        when(orderStore.sumPlannedBuyByAccountAndDate(any(), any())).thenReturn(new BigDecimal("100.00"));
        when(marginPort.getUsdBuyableAmount(TRADING_ACCOUNT.brokerRef())).thenReturn(new BigDecimal("1000.00"));

        Map<UUID, NextOrdersPreview> result = service.previewBatch(ACCOUNT.id(), ACCOUNT.userId());

        verify(marginPort, times(1)).getUsdBuyableAmount(any());
        assertThat(result.get(STRATEGY.id()).accountCashCheck().requiredBuyUsd()).isEqualByComparingTo("424.32");
        assertThat(result.get(sibling.id()).accountCashCheck()).isEqualTo(result.get(STRATEGY.id()).accountCashCheck());
    }
    // 정지 전략 카드는 유지하되 그 가상 BUY는 계좌 경고의 필요 현금에 합산하지 않는다
    @Test
    void accountCashCheck_excludesPausedStrategyBuy_butKeepsItsCard() {
        Strategy paused = aStrategy()
                .accountId(ACCOUNT.id())
                .status(StrategyStatus.PAUSED)
                .ticker(StrategyTicker.TQQQ)
                .build();
        StrategyCycle pausedCycle = aStrategyCycle()
                .strategyId(paused.id())
                .strategyVersionId(UUID.randomUUID())
                .startAmount(new BigDecimal("1000.00"))
                .startDate(LocalDate.now(FIXED).minusDays(7))
                .build();
        when(strategyStore.findByAccountId(ACCOUNT.id())).thenReturn(List.of(STRATEGY, paused));
        when(strategyCycleStore.findLatestByStrategyIds(List.of(STRATEGY.id(), paused.id())))
                .thenReturn(Map.of(STRATEGY.id(), STRATEGY_CYCLE, paused.id(), pausedCycle));
        stubPlan(STRATEGY, STRATEGY_CYCLE, buyOrder(StrategyTicker.SOXL, 8, "38.04")); // 304.32
        stubPlan(paused, pausedCycle, buyOrder(StrategyTicker.TQQQ, 2, "10.00"));      // 20.00 — 합산 제외
        when(marginPort.getUsdBuyableAmount(TRADING_ACCOUNT.brokerRef())).thenReturn(new BigDecimal("1000.00"));

        Map<UUID, NextOrdersPreview> result = service.previewBatch(ACCOUNT.id(), ACCOUNT.userId());

        assertThat(result).containsKeys(STRATEGY.id(), paused.id());
        assertThat(result.get(paused.id()).accountCashCheck().requiredBuyUsd()).isEqualByComparingTo("304.32");
    }

    // 원장 fit 후 금액만 필요 BUY로 센다 — 축소면 축소 후 금액, 거절이면 신규 BUY 0
    @Test
    void accountCashCheck_usesLedgerFitResult_trimmedAndRejected() {
        PlannedOrder original = buyOrder(StrategyTicker.SOXL, 8, "38.04");
        stubPlan(STRATEGY, STRATEGY_CYCLE, original);
        when(ledgerBudget.remaining(eq(STRATEGY_CYCLE), any(), any(), any())).thenReturn(new BigDecimal("100.00"));
        when(orderStore.sumPlannedBuyByAccountAndDate(any(), any())).thenReturn(new BigDecimal("50.00"));
        when(marginPort.getUsdBuyableAmount(TRADING_ACCOUNT.brokerRef())).thenReturn(new BigDecimal("1000.00"));
        // 축소: 8주 -> 2주 (76.08) + PLANNED 50
        when(ledgerBudget.fit(eq(StrategyType.INFINITE), any(), any()))
                .thenReturn(new StrategyLedgerBudget.LedgerFit(List.of(buyOrder(StrategyTicker.SOXL, 2, "38.04")), new BigDecimal("304.32"), true, false));

        NextOrdersPreview trimmed = service.preview(STRATEGY.id(), ACCOUNT.userId());
        assertThat(trimmed.accountCashCheck().requiredBuyUsd()).isEqualByComparingTo("126.08");
        // 화면이 "8주에서 2주로"를 보여줄 수 있게 원본·축소 수량을 함께 낸다
        assertThat(trimmed.ledgerCheck().requiredBuyQuantity()).isEqualTo(8);
        assertThat(trimmed.ledgerCheck().fittedBuyQuantity()).isEqualTo(2);

        // 거절: BUY 없음 -> PLANNED 합만 남는다
        when(ledgerBudget.fit(eq(StrategyType.INFINITE), any(), any()))
                .thenReturn(new StrategyLedgerBudget.LedgerFit(List.of(), new BigDecimal("304.32"), false, true));

        NextOrdersPreview rejected = service.preview(STRATEGY.id(), ACCOUNT.userId());
        assertThat(rejected.accountCashCheck().requiredBuyUsd()).isEqualByComparingTo("50.00");
        assertThat(rejected.ledgerCheck().fittedBuyQuantity()).isZero();
    }

    // 체결량을 모르는 취소 매수는 배치처럼 VR 사이클 한도에서도 뺀다 — 한도 750에서 700을 취소했으면 50만 남는다
    @Test
    void unknownCancelledFillLimitsVrPreviewToCycleLimit() {
        VrPosition position = new VrPosition(new AccountBalance(0, null, new BigDecimal("2000.00")),
                BigDecimal.ZERO, new BigDecimal("15.00"), new BigDecimal("750.00"), BigDecimal.ZERO);
        Strategy vr = aStrategy().accountId(ACCOUNT.id()).type(StrategyType.VR).ticker(StrategyTicker.TQQQ).build();
        StrategyCycle cycle = aStrategyCycle().strategyId(vr.id()).startDate(STRATEGY_CYCLE.startDate()).build();
        when(strategyStore.findByAccountId(ACCOUNT.id())).thenReturn(List.of(vr));
        when(strategyCycleStore.findLatestByStrategyIds(List.of(vr.id()))).thenReturn(Map.of(vr.id(), cycle));
        when(planBuilder.build(eq(vr), eq(TRADING_ACCOUNT), eq(cycle), any(), any())).thenReturn(new StrategyOrderPlanBuilder.PlanResult(
                new CycleOrderStrategy.OrderPlan(position, List.of(buyOrder(StrategyTicker.TQQQ, 7, "100.00"))), null));
        when(ledgerBudget.unreportedCancelledBuys(eq(cycle), any())).thenReturn(List.of(
                anOrder().quantity(BigDecimal.valueOf(7)).price(new BigDecimal("100.00")).status(OrderStatus.CANCELLED).build()));

        NextOrdersPreview result = service.previewBatch(ACCOUNT.id(), ACCOUNT.userId()).get(vr.id());

        assertThat(result.ledgerCheck().remainingLedger()).isEqualByComparingTo("50.00");
        verify(ledgerBudget).fit(eq(StrategyType.VR), any(), eq(new BigDecimal("50.00")));
    }

    // ===== 계좌 보유 수량 SELL 경고(accountHoldingsCheck) =====

    private static PlannedOrder sellOrder(StrategyTicker ticker, int qty, String price) {
        return PlannedOrder.of(LocalDate.now(FIXED), ticker, OrderType.LIMIT, OrderDirection.SELL, qty, new BigDecimal(price));
    }

    @Test
    void accountHoldingsCheck_insufficient_whenSellableBelowRequired() {
        stubPlan(STRATEGY, STRATEGY_CYCLE, sellOrder(StrategyTicker.SOXL, 5, "40.00"));
        when(orderStore.sumPlannedOrPlacedSellQuantityByAccountAndDateAndTicker(eq(ACCOUNT.id()), any(), eq(StrategyTicker.SOXL))).thenReturn(2);
        when(sellableQuantityPort.getSellableQuantity(StrategyTicker.SOXL, TRADING_ACCOUNT.brokerRef()))
                .thenReturn(new SellableQuantity("SOXL", 6));

        NextOrdersPreview result = service.preview(STRATEGY.id(), ACCOUNT.userId());

        assertThat(result.accountHoldingsCheck().sufficient()).isFalse();
        assertThat(result.accountHoldingsCheck().availableQuantity()).isEqualByComparingTo("6");
        assertThat(result.accountHoldingsCheck().requiredSellQuantity()).isEqualByComparingTo("7"); // 저장 SELL 2 + 신규 5
    }

    @Test
    void accountHoldingsCheck_sufficient_whenSellableCoversRequired() {
        stubPlan(STRATEGY, STRATEGY_CYCLE, sellOrder(StrategyTicker.SOXL, 5, "40.00"));
        when(sellableQuantityPort.getSellableQuantity(StrategyTicker.SOXL, TRADING_ACCOUNT.brokerRef()))
                .thenReturn(new SellableQuantity("SOXL", 5));

        assertThat(service.preview(STRATEGY.id(), ACCOUNT.userId()).accountHoldingsCheck().sufficient()).isTrue();
    }

    @Test
    void accountHoldingsCheck_isNull_whenSellablePortThrows() {
        stubPlan(STRATEGY, STRATEGY_CYCLE, sellOrder(StrategyTicker.SOXL, 5, "40.00"));
        when(sellableQuantityPort.getSellableQuantity(any(), any())).thenThrow(new IllegalStateException("증권사 오류"));

        NextOrdersPreview result = service.preview(STRATEGY.id(), ACCOUNT.userId());

        assertThat(result.accountHoldingsCheck()).isNull();
        assertThat(result.orders()).hasSize(1); // preview 자체는 정상
    }

    @Test
    void accountHoldingsCheck_isNull_andSellableNotCalled_whenNoSell() {
        stubPlan(STRATEGY, STRATEGY_CYCLE, buyOrder(StrategyTicker.SOXL, 8, "38.04"));
        when(marginPort.getUsdBuyableAmount(any())).thenReturn(new BigDecimal("1000.00"));

        NextOrdersPreview result = service.preview(STRATEGY.id(), ACCOUNT.userId());

        assertThat(result.accountHoldingsCheck()).isNull();
        verifyNoInteractions(sellableQuantityPort);
    }

    @Test
    void accountHoldingsCheck_isNull_andSellableNotCalled_forMockAccount() {
        Account mock = anAccount().nickname("모의").accountNo("123").broker(Broker.MOCK).build();
        Strategy mockStrategy = aStrategy().accountId(mock.id()).build();
        StrategyCycle mockCycle = aStrategyCycle()
                .strategyId(mockStrategy.id())
                .strategyVersionId(UUID.randomUUID())
                .startAmount(new BigDecimal("1000.00"))
                .startDate(LocalDate.now(FIXED).minusDays(7))
                .build();
        when(accountPort.requireOwnedAccount(mock.id(), mock.userId())).thenReturn(mock);
        when(strategyStore.findByAccountId(mock.id())).thenReturn(List.of(mockStrategy));
        when(strategyCycleStore.findLatestByStrategyIds(List.of(mockStrategy.id()))).thenReturn(Map.of(mockStrategy.id(), mockCycle));
        when(planBuilder.build(eq(mockStrategy), any(), eq(mockCycle), any(), any()))
                .thenReturn(new StrategyOrderPlanBuilder.PlanResult(
                        new CycleOrderStrategy.OrderPlan(PlanState.NONE, List.of(sellOrder(StrategyTicker.SOXL, 5, "40.00"))), null));

        Map<UUID, NextOrdersPreview> result = service.previewBatch(mock.id(), mock.userId());

        assertThat(result.get(mockStrategy.id()).accountHoldingsCheck()).isNull();
        verifyNoInteractions(sellableQuantityPort);
    }

    @Test
    void accountHoldingsCheck_callsSellableOncePerTicker_andAggregatesStrategiesOfSameTicker() {
        Strategy sibling = aStrategy().accountId(ACCOUNT.id()).build();
        StrategyCycle siblingCycle = aStrategyCycle()
                .strategyId(sibling.id())
                .strategyVersionId(UUID.randomUUID())
                .startAmount(new BigDecimal("1000.00"))
                .startDate(LocalDate.now(FIXED).minusDays(7))
                .build();
        when(strategyStore.findByAccountId(ACCOUNT.id())).thenReturn(List.of(STRATEGY, sibling));
        when(strategyCycleStore.findLatestByStrategyIds(List.of(STRATEGY.id(), sibling.id())))
                .thenReturn(Map.of(STRATEGY.id(), STRATEGY_CYCLE, sibling.id(), siblingCycle));
        stubPlan(STRATEGY, STRATEGY_CYCLE, sellOrder(StrategyTicker.SOXL, 3, "40.00"));
        stubPlan(sibling, siblingCycle, sellOrder(StrategyTicker.SOXL, 4, "40.00"));
        when(sellableQuantityPort.getSellableQuantity(StrategyTicker.SOXL, TRADING_ACCOUNT.brokerRef()))
                .thenReturn(new SellableQuantity("SOXL", 10));

        Map<UUID, NextOrdersPreview> result = service.previewBatch(ACCOUNT.id(), ACCOUNT.userId());

        verify(sellableQuantityPort, times(1)).getSellableQuantity(any(), any());
        assertThat(result.get(STRATEGY.id()).accountHoldingsCheck().requiredSellQuantity()).isEqualByComparingTo("7");
        assertThat(result.get(sibling.id()).accountHoldingsCheck()).isEqualTo(result.get(STRATEGY.id()).accountHoldingsCheck());
    }

    // ===== 배치가 저장 직전에 뺄 매도(droppedSellQuantity) =====

    private static CyclePosition holding(UUID cycleId, int holdings) {
        return aCyclePosition().strategyCycleId(cycleId).holdings(BigDecimal.valueOf(holdings)).build();
    }

    private static PlannedOrder sellAt(OrderTiming timing, int qty) {
        return PlannedOrder.of(LocalDate.now(FIXED), StrategyTicker.SOXL, OrderType.LIMIT, OrderDirection.SELL, qty, new BigDecimal("40.00"), timing);
    }

    private void stubHoldings(int holdings) {
        doReturn(Map.of(STRATEGY_CYCLE.id(), holding(STRATEGY_CYCLE.id(), holdings))).when(cyclePositionStore).findLatestByCycleIds(any());
    }

    @Test
    void droppedSell_부분_체결_뒤_취소한_매도의_체결분만큼_보유가_모자라면_배치처럼_매도를_뺀다() {
        stubPlan(STRATEGY, STRATEGY_CYCLE, sellAt(OrderTiming.AT_CLOSE, 10));
        stubHoldings(10);
        when(ledgerBudget.unreportedCancelledSells(eq(STRATEGY_CYCLE), any()))
                .thenReturn(List.of(Order.fromPlanned(sellAt(OrderTiming.AT_CLOSE, 3), null, null)));

        NextOrdersPreview result = service.preview(STRATEGY.id(), ACCOUNT.userId());

        assertThat(result.droppedSellQuantity()).isEqualTo(10);
        assertThat(OrderPreviewWarning.of(result)).extracting(OrderPreviewWarning::detail)
                .containsExactly("팔 수 있는 수량이 부족해 매도 10주를 내지 않습니다.");
        verifyNoInteractions(sellableQuantityPort); // 나가지 않을 매도로 증권사 수량을 묻지 않는다
    }

    @Test
    void droppedSell_개장_매도_접수_뒤_인출로_보유가_줄면_마감_매도를_뺀다() {
        stubPlan(STRATEGY, STRATEGY_CYCLE, sellAt(OrderTiming.AT_CLOSE, 2));
        stubHoldings(8);
        when(orderStore.findPlannedOrPlacedByCycleIdsAndDate(any(), any())).thenReturn(Map.of(STRATEGY_CYCLE.id(),
                List.of(Order.fromPlanned(sellAt(OrderTiming.AT_OPEN, 7).withLeg("OPEN_SELL"), null, null))));

        assertThat(service.preview(STRATEGY.id(), ACCOUNT.userId()).droppedSellQuantity()).isEqualTo(2);
    }

    @Test
    void droppedSell_보유와_같은_수량까지는_빼지_않는다() {
        stubPlan(STRATEGY, STRATEGY_CYCLE, sellAt(OrderTiming.AT_OPEN, 7), sellAt(OrderTiming.AT_CLOSE, 3));
        stubHoldings(10);

        assertThat(service.preview(STRATEGY.id(), ACCOUNT.userId()).droppedSellQuantity()).isZero();
    }

    // 배치는 개장·마감을 따로 저장한다 — 넘는 쪽만 빠지고 나머지는 나간다
    @Test
    void droppedSell_접수_시점별로_따로_판정한다() {
        stubPlan(STRATEGY, STRATEGY_CYCLE, sellAt(OrderTiming.AT_OPEN, 7), sellAt(OrderTiming.AT_CLOSE, 3));
        stubHoldings(5);
        when(sellableQuantityPort.getSellableQuantity(StrategyTicker.SOXL, TRADING_ACCOUNT.brokerRef()))
                .thenReturn(new SellableQuantity("SOXL", 5));

        NextOrdersPreview result = service.preview(STRATEGY.id(), ACCOUNT.userId());

        assertThat(result.droppedSellQuantity()).isEqualTo(7);
        assertThat(result.accountHoldingsCheck().requiredSellQuantity()).isEqualByComparingTo("3"); // 빠질 7주는 필요 수량에 넣지 않는다
    }

    // 취소한 개장 매도 7주는 신규 후보로 다시 잡히지만 마감 배치는 마감분만 낸다 — 가용 10-3=7주 안이라 정상 접수된다
    @Test
    void droppedSell_부분_체결_뒤_취소한_개장_매도가_마감_매도를_막는다고_알리지_않는다() {
        stubPlan(STRATEGY, STRATEGY_CYCLE, sellAt(OrderTiming.AT_OPEN, 7), sellAt(OrderTiming.AT_CLOSE, 3));
        stubHoldings(10);
        when(ledgerBudget.unreportedCancelledSells(eq(STRATEGY_CYCLE), any()))
                .thenReturn(List.of(Order.fromPlanned(sellAt(OrderTiming.AT_OPEN, 3), null, null)));

        assertThat(service.preview(STRATEGY.id(), ACCOUNT.userId()).droppedSellQuantity()).isZero();
    }

    private void givenSplitPending() {
        when(splitStore.findPendingStrategyIds(List.of(STRATEGY.id()))).thenReturn(Set.of(STRATEGY.id()));
    }

    // 최신 사이클을 바꿔 끼운다
    private void givenCycle(StrategyCycle cycle) {
        when(strategyCycleStore.findLatestByStrategyIds(List.of(STRATEGY.id()))).thenReturn(Map.of(STRATEGY.id(), cycle));
    }

    @Test
    void 분할_대기면_SPLIT_PENDING이고_계획을_계산하지_않는다() {
        givenSplitPending();

        NextOrdersPreview result = service.preview(STRATEGY.id(), ACCOUNT.userId());

        assertThat(result.skipReason()).isEqualTo(SkipReason.SPLIT_PENDING);
        assertThat(result.orders()).isEmpty();
        assertThat(result.ledgerCheck()).isNull();
        verifyNoInteractions(planBuilder);
        verify(splitStore).findPendingStrategyIds(List.of(STRATEGY.id()));
        verifyNoMoreInteractions(splitStore); // 읽기 전용 — PENDING을 만들지 않는다
    }

    @Test
    void 정지한_전략도_분할_대기면_SPLIT_PENDING이다() {
        givenSplitPending();
        Strategy paused = aStrategy().id(STRATEGY.id()).accountId(ACCOUNT.id()).status(StrategyStatus.PAUSED).build();
        when(strategyStore.findByIdOrThrow(STRATEGY.id())).thenReturn(paused);

        assertThat(service.preview(STRATEGY.id(), ACCOUNT.userId()).skipReason()).isEqualTo(SkipReason.SPLIT_PENDING);
    }

    @Test
    void 종료된_사이클은_분할_대기여도_CYCLE_ENDED다() {
        givenSplitPending();
        givenCycle(aStrategyCycle().strategyId(STRATEGY.id())
                .startDate(LocalDate.now(FIXED).minusDays(7)).endDate(LocalDate.now(FIXED).minusDays(1)).build());

        assertThat(service.preview(STRATEGY.id(), ACCOUNT.userId()).skipReason()).isEqualTo(SkipReason.CYCLE_ENDED);
    }

    @Test
    void 시작전이면_SCHEDULED_START_NOT_REACHED다() {
        givenSplitPending();
        givenCycle(aStrategyCycle().strategyId(STRATEGY.id()).startDate(LocalDate.now(FIXED).plusDays(30)).build());

        assertThat(service.preview(STRATEGY.id(), ACCOUNT.userId()).skipReason()).isEqualTo(SkipReason.SCHEDULED_START_NOT_REACHED);
    }
}
