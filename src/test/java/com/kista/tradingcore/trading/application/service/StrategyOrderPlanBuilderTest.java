package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.application.service.kind.PlanRequest;
import com.kista.tradingcore.matching.domain.model.PlanState;
import com.kista.tradingcore.matching.domain.strategy.DcaInput;
import com.kista.tradingcore.trading.application.service.support.TradingBalanceLoader;

import com.kista.tradingcore.trading.domain.model.TradingAccount;
import com.kista.tradingcore.trading.application.port.output.OrderPort;
import com.kista.tradingcore.trading.domain.model.NextOrdersPreview.SkipReason;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBase;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.privacy.application.port.output.PrivacyTradePort;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategy;
import com.kista.tradingcore.support.TradingFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.*;
import com.kista.shared.kernel.StrategyType;

@ExtendWith(MockitoExtension.class)
class StrategyOrderPlanBuilderTest {

    @Mock TradingBalanceLoader balanceLoader;
    @Mock MarketDataClient marketData;
    @Mock PrivacyTradePort privacyTradePort;
    @Mock CycleOrderComputer orderComputer;
    @Mock OrderPort orderPort;
    @Mock DcaPlanInputCollector dcaInputCollector;
    @Mock PrivacyBaseGuard privacyBaseGuard;

    StrategyOrderPlanBuilder builder;

    TradingAccount account = TradingFixtures.tradingAccount(UUID.randomUUID(), UUID.randomUUID());
    Strategy strategy = aStrategy().accountId(account.id()).build();
    StrategyCycle cycle = aStrategyCycle()
            .strategyId(strategy.id())
            .strategyVersionId(UUID.randomUUID())
            .startAmount(new BigDecimal("1000.00"))
            .startDate(LocalDate.now())
            .build();
    LocalDate today = LocalDate.now();
    // 전일종가가 필요한 전략(INFINITE·PRIVACY·VR) 테스트에서 시세 호출 stub 대신 쓰는 캐시
    static final Map<StrategyTicker, BigDecimal> PREV_CLOSES = Map.of(StrategyTicker.SOXL, new BigDecimal("21.00"));

    @BeforeEach
    void setUp() {
        builder = new StrategyOrderPlanBuilder(balanceLoader, marketData, privacyTradePort, orderComputer, privacyBaseGuard,
                orderPort, dcaInputCollector);
    }

    @Test
    void build_returnsSkip_whenBalanceLoadIsSkip() {
        when(balanceLoader.tryLoadBalance(strategy))
                .thenReturn(new TradingBalanceLoader.BalanceLoad(null, SkipReason.NO_CYCLE_HISTORY));

        StrategyOrderPlanBuilder.PlanResult result = builder.build(strategy, account, cycle, today, Map.of());

        assertThat(result.isSkip()).isTrue();
        assertThat(result.skipReason()).isEqualTo(SkipReason.NO_CYCLE_HISTORY);
        verifyNoInteractions(orderComputer);
    }

    @Test
    void build_fetchesPrevClose_whenStrategyRequiresIt() {
        AccountBalance balance = new AccountBalance(10, new BigDecimal("20.00"), new BigDecimal("1000.00"));
        when(balanceLoader.tryLoadBalance(strategy))
                .thenReturn(new TradingBalanceLoader.BalanceLoad(balance, null));
        when(marketData.requireLatestClose(StrategyTicker.SOXL)).thenReturn(new BigDecimal("21.00"));
        CycleOrderStrategy.OrderPlan plan = new CycleOrderStrategy.OrderPlan(PlanState.NONE, List.of());
        when(orderComputer.compute(balance, account.id(),
                new PlanRequest(strategy, cycle, today, new BigDecimal("21.00"), null, null, null)))
                .thenReturn(Optional.of(plan));

        StrategyOrderPlanBuilder.PlanResult result = builder.build(strategy, account, cycle, today, Map.of());

        assertThat(result.isSkip()).isFalse();
        assertThat(result.plan()).isSameAs(plan);
    }

    @Test
    void build_fetchesPrevClose_forVrPreviewReferencePrice() {
        Strategy vrStrategy = aStrategy()
                .accountId(account.id())
                .type(StrategyType.VR)
                .ticker(StrategyTicker.TQQQ)
                .build();
        StrategyCycle vrCycle = aStrategyCycle()
                .strategyId(vrStrategy.id())
                .strategyVersionId(UUID.randomUUID())
                .startAmount(new BigDecimal("1000.00"))
                .startDate(today)
                .build();
        AccountBalance balance = new AccountBalance(0, BigDecimal.ZERO, new BigDecimal("1000.00"));
        when(balanceLoader.tryLoadBalance(vrStrategy))
                .thenReturn(new TradingBalanceLoader.BalanceLoad(balance, null));
        when(marketData.requireLatestClose(StrategyTicker.TQQQ)).thenReturn(new BigDecimal("100.00"));
        CycleOrderStrategy.OrderPlan plan = new CycleOrderStrategy.OrderPlan(PlanState.NONE, List.of());
        when(orderComputer.compute(eq(balance), eq(account.id()), any(PlanRequest.class)))
                .thenReturn(Optional.of(plan));

        StrategyOrderPlanBuilder.PlanResult result = builder.build(vrStrategy, account, vrCycle, today, Map.of());

        assertThat(result.isSkip()).isFalse();
        assertThat(result.plan()).isSameAs(plan);
        verify(marketData).requireLatestClose(StrategyTicker.TQQQ);
        verify(orderComputer).compute(balance, account.id(),
                new PlanRequest(vrStrategy, vrCycle, today, new BigDecimal("100.00"), null, null, null));
    }

    // 전일종가가 필요 없는 전략(DCA) — 시세 조회 없이 회차 입력만 수집해 계산한다
    @Test
    void build_skipsPrevCloseFetch_whenStrategyDoesNotRequireIt() {
        Strategy dca = aStrategy().accountId(account.id()).type(StrategyType.DCA).ticker(StrategyTicker.QLD).build();
        AccountBalance balance = new AccountBalance(10, new BigDecimal("20.00"), new BigDecimal("1000.00"));
        when(balanceLoader.tryLoadBalance(dca))
                .thenReturn(new TradingBalanceLoader.BalanceLoad(balance, null));
        var dcaInputs = new DcaInput(List.of());
        when(orderPort.findPlannedOrPlacedByCycleAndDate(cycle.id(), today)).thenReturn(List.of());
        when(dcaInputCollector.collectForPreview(any(), eq(today), any(), eq(List.of()), eq(balance)))
                .thenReturn(new DcaCollected(dcaInputs, Map.of()));
        CycleOrderStrategy.OrderPlan plan = new CycleOrderStrategy.OrderPlan(PlanState.NONE, List.of());
        when(orderComputer.compute(balance, account.id(),
                new PlanRequest(dca, cycle, today, null, null, null, dcaInputs)))
                .thenReturn(Optional.of(plan));

        StrategyOrderPlanBuilder.PlanResult result = builder.build(dca, account, cycle, today, Map.of());

        assertThat(result.isSkip()).isFalse();
        verify(marketData, never()).requireLatestClose(any());
    }

    @Test
    void build_usesPrevCloseCache_insteadOfLiveCall_whenTickerPresent() {
        AccountBalance balance = new AccountBalance(10, new BigDecimal("20.00"), new BigDecimal("1000.00"));
        when(balanceLoader.tryLoadBalance(strategy))
                .thenReturn(new TradingBalanceLoader.BalanceLoad(balance, null));
        CycleOrderStrategy.OrderPlan plan = new CycleOrderStrategy.OrderPlan(PlanState.NONE, List.of());
        when(orderComputer.compute(balance, account.id(),
                new PlanRequest(strategy, cycle, today, new BigDecimal("22.00"), null, null, null)))
                .thenReturn(Optional.of(plan));
        Map<StrategyTicker, BigDecimal> prevCloseCache = Map.of(StrategyTicker.SOXL, new BigDecimal("22.00"));

        StrategyOrderPlanBuilder.PlanResult result = builder.build(strategy, account, cycle, today, prevCloseCache);

        assertThat(result.isSkip()).isFalse();
        assertThat(result.plan()).isSameAs(plan);
        verify(marketData, never()).requireLatestClose(any());
    }

    @Test
    void build_fallsBackToLiveCall_whenTickerMissingFromPrevCloseCache() {
        AccountBalance balance = new AccountBalance(10, new BigDecimal("20.00"), new BigDecimal("1000.00"));
        when(balanceLoader.tryLoadBalance(strategy))
                .thenReturn(new TradingBalanceLoader.BalanceLoad(balance, null));
        when(marketData.requireLatestClose(StrategyTicker.SOXL)).thenReturn(new BigDecimal("21.00"));
        CycleOrderStrategy.OrderPlan plan = new CycleOrderStrategy.OrderPlan(PlanState.NONE, List.of());
        when(orderComputer.compute(balance, account.id(),
                new PlanRequest(strategy, cycle, today, new BigDecimal("21.00"), null, null, null)))
                .thenReturn(Optional.of(plan));

        StrategyOrderPlanBuilder.PlanResult result = builder.build(strategy, account, cycle, today, Map.of());

        assertThat(result.isSkip()).isFalse();
        verify(marketData).requireLatestClose(StrategyTicker.SOXL);
    }

    @Test
    void build_returnsSkipNoPrivacyBase_whenComputeReturnsEmpty() {
        AccountBalance balance = new AccountBalance(10, new BigDecimal("20.00"), new BigDecimal("1000.00"));
        when(balanceLoader.tryLoadBalance(strategy))
                .thenReturn(new TradingBalanceLoader.BalanceLoad(balance, null));
        when(orderComputer.compute(balance, account.id(),
                new PlanRequest(strategy, cycle, today, new BigDecimal("21.00"), null, null, null)))
                .thenReturn(Optional.empty());

        StrategyOrderPlanBuilder.PlanResult result = builder.build(strategy, account, cycle, today, PREV_CLOSES);

        assertThat(result.isSkip()).isTrue();
        assertThat(result.skipReason()).isEqualTo(SkipReason.NO_PRIVACY_BASE);
    }

    @Test
    void build_returnsPrivacyBaseBlocked_whenGuardRejectsBase() {
        Strategy privacy = aStrategy().accountId(account.id()).type(StrategyType.PRIVACY).build();
        AccountBalance balance = new AccountBalance(10, new BigDecimal("20.00"), new BigDecimal("1000.00"));
        PrivacyTradeBase base = new PrivacyTradeBase(
                UUID.randomUUID(), new BigDecimal("20.00"), 10, BigDecimal.ZERO, new BigDecimal("20.00"), List.of());
        when(balanceLoader.tryLoadBalance(privacy)).thenReturn(new TradingBalanceLoader.BalanceLoad(balance, null));
        when(privacyTradePort.findTodayTrade(today)).thenReturn(Optional.of(base));
        when(privacyBaseGuard.usable(base)).thenReturn(false);

        StrategyOrderPlanBuilder.PlanResult result = builder.build(privacy, account, cycle, today, PREV_CLOSES);

        assertThat(result.isSkip()).isTrue();
        assertThat(result.skipReason()).isEqualTo(SkipReason.PRIVACY_BASE_BLOCKED);
        verifyNoInteractions(orderComputer);
    }

    @Test
    void build_computesNormally_whenGuardAcceptsPrivacyBase() {
        Strategy privacy = aStrategy().accountId(account.id()).type(StrategyType.PRIVACY).build();
        AccountBalance balance = new AccountBalance(10, new BigDecimal("20.00"), new BigDecimal("1000.00"));
        PrivacyTradeBase base = new PrivacyTradeBase(
                UUID.randomUUID(), new BigDecimal("20.00"), 10, BigDecimal.ZERO, new BigDecimal("20.00"), List.of());
        CycleOrderStrategy.OrderPlan plan = new CycleOrderStrategy.OrderPlan(PlanState.NONE, List.of());
        when(balanceLoader.tryLoadBalance(privacy)).thenReturn(new TradingBalanceLoader.BalanceLoad(balance, null));
        when(privacyTradePort.findTodayTrade(today)).thenReturn(Optional.of(base));
        when(privacyBaseGuard.usable(base)).thenReturn(true);
        when(orderComputer.compute(balance, account.id(),
                new PlanRequest(privacy, cycle, today, new BigDecimal("21.00"), null, base, null)))
                .thenReturn(Optional.of(plan));

        StrategyOrderPlanBuilder.PlanResult result = builder.build(privacy, account, cycle, today, PREV_CLOSES);

        assertThat(result.plan()).isSameAs(plan);
    }

    @Test
    void build_returnsPrivacyBaseBlocked_whenValuationInvalid() {
        Strategy privacy = aStrategy().accountId(account.id()).type(StrategyType.PRIVACY).build();
        AccountBalance balance = new AccountBalance(0, null, new BigDecimal("1000.00"));
        when(balanceLoader.tryLoadBalance(privacy)).thenReturn(new TradingBalanceLoader.BalanceLoad(balance, null));
        when(orderComputer.compute(balance, account.id(),
                new PlanRequest(privacy, cycle, today, new BigDecimal("21.00"), null, null, null)))
                .thenThrow(new com.kista.tradingcore.matching.domain.strategy.PrivacyValuationException("FIDA 자산이 유효하지 않습니다."));

        StrategyOrderPlanBuilder.PlanResult result = builder.build(privacy, account, cycle, today, PREV_CLOSES);

        assertThat(result.plan()).isNull();
        assertThat(result.skipReason()).isEqualTo(SkipReason.PRIVACY_BASE_BLOCKED);
    }
}
