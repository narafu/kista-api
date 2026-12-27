package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StockSplitStore;
import com.kista.tradingcore.trading.application.service.kind.PlanRequest;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.trading.domain.model.Strategy; import com.kista.tradingcore.trading.domain.model.*;
import com.kista.tradingcore.matching.domain.model.*;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.trading.domain.creation.*;
import com.kista.tradingcore.matching.domain.strategy.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static com.kista.tradingcore.support.TradingFixtures.anOrder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.kista.shared.kernel.StrategyType;

// CycleOrderComputer 단위 테스트: VR 분기 VrInput 조립, fail-fast, 비VR null 유지
@ExtendWith(MockitoExtension.class)
class CycleOrderComputerTest {

    @Mock CyclePositionStore cyclePositionStore;
    @Mock StrategyStore strategyStore;
    @Mock StrategyCycleStore strategyCycleStore;
    @Mock OrderStore orderStore;
    @Mock StockSplitStore splitStore; // 반영이 끝난 주식분할 — 기본은 없음
    @Mock com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient alpaca;
    @Mock com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort marketCalendarPort;
    @Mock InfiniteStrategy infiniteStrategy;
    @Mock VrStrategy vrStrategy;
    @Mock PrivacyStrategy privacyStrategy;
    @Mock CycleOrderStrategies mockStrategies;
    @Mock CycleOrderStrategy mockPrivacyOrderStrategy;

    CycleOrderComputer computer;

    static final UUID ACCOUNT_ID = UUID.randomUUID();
    static final UUID STRATEGY_VERSION_ID = UUID.randomUUID();

    // INFINITE 전략
    static final Strategy INFINITE_STRATEGY = aStrategy().accountId(ACCOUNT_ID).build();
    // VR 전략
    static final Strategy VR_STRATEGY = aStrategy().accountId(ACCOUNT_ID).type(StrategyType.VR).build();
    // VR 사이클 (strategyVersionId 포함)
    static final StrategyCycle VR_CYCLE = aStrategyCycle()
            .strategyId(VR_STRATEGY.id())
            .strategyVersionId(STRATEGY_VERSION_ID)
            .startAmount(new BigDecimal("5000.00"))
            .startDate(LocalDate.now())
            .build();
    // INFINITE 사이클
    static final StrategyCycle INFINITE_CYCLE = aStrategyCycle()
            .strategyId(INFINITE_STRATEGY.id())
            .strategyVersionId(STRATEGY_VERSION_ID)
            .startAmount(new BigDecimal("5000.00"))
            .startDate(LocalDate.now())
            .build();

    static final AccountBalance BALANCE = new AccountBalance(0, null, new BigDecimal("5000.00"));
    static final BigDecimal CURRENT_PRICE = new BigDecimal("22.00");
    static final LocalDate VR_START_DATE = LocalDate.of(2026, 7, 6);
    static final LocalDate VR_TRADE_DATE = LocalDate.of(2026, 7, 10);

    @BeforeEach
    void setUp() {
        // INFINITE 리버스모드 판단 기본값 stub
        lenient().when(cyclePositionStore.findLatestInfiniteDetails(any(), anyInt())).thenReturn(List.of());
        lenient().when(strategyStore.findInfiniteDetail(any()))
                .thenReturn(Optional.of(new StrategyInfiniteDetail(STRATEGY_VERSION_ID, 20)));
        lenient().when(strategyStore.findActiveInfiniteDetail(any()))
                .thenReturn(Optional.of(new StrategyInfiniteDetail(STRATEGY_VERSION_ID, 20)));
        lenient().when(cyclePositionStore.findFirstOne(any())).thenAnswer(invocation -> Optional.of(
                CyclePosition.cycleStartSnapshot(invocation.getArgument(0), new BigDecimal("5000.00"), CURRENT_PRICE)));

        // CycleOrderStrategies에 InfiniteCycleOrderStrategy와 VrCycleOrderStrategy 등록
        ReverseInfiniteStrategy reverseStrategy = mock(ReverseInfiniteStrategy.class);
        CycleOrderStrategies cycleStrategies = new CycleOrderStrategies(List.of(
                new InfiniteCycleOrderStrategy(infiniteStrategy, reverseStrategy),
                new VrCycleOrderStrategy(vrStrategy)));

        lenient().when(marketCalendarPort.usSessionDateOf(any())).thenAnswer(inv -> ((java.time.LocalDate) inv.getArgument(0)).minusDays(1)); // KST 거래일 → 미국 세션일
        computer = TestCycleOrderComputers.create(
                cycleStrategies, cyclePositionStore,
                strategyStore, strategyCycleStore, orderStore, alpaca, marketCalendarPort);
    }

    @Test
    @DisplayName("VR 전략 — VrInput 필드 모두 조립 후 buildOrders까지 전달")
    void compute_vrStrategy_assemblesVrInputCorrectly() {
        // VR 사이클 상세 (value·poolLimitRate)
        StrategyCycleVrDetail cycleVr = new StrategyCycleVrDetail(
                VR_CYCLE.id(), new BigDecimal("1000.00"), 10, new BigDecimal("2500.00"), 0L);
        // VR 전략 버전 상세 (bandWidth)
        StrategyVrDetail vrDetail = new StrategyVrDetail(STRATEGY_VERSION_ID, 4, new BigDecimal("15.00"), 0,
                10, 52, 26, 10, new BigDecimal("0.75"), 52, 26, new BigDecimal("0.75"));
        BigDecimal poolUsed = new BigDecimal("300.00");

        when(strategyCycleStore.findVrDetail(VR_CYCLE.id())).thenReturn(Optional.of(cycleVr));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(vrDetail));
        when(orderStore.sumFilledBuyAmountByCycleId(VR_CYCLE.id())).thenReturn(poolUsed);
        when(vrStrategy.buildOrders(any(VrPosition.class), eq(StrategyTicker.SOXL), any(), any()))
                .thenReturn(List.of());

        computer.compute(BALANCE, null,
                new PlanRequest(VR_STRATEGY, VR_CYCLE, LocalDate.now(), null, CURRENT_PRICE, null, null));

        // VrInput 조립 확인: value·bandWidth·poolLimit·poolUsed가 VrPosition에 전달됨
        verify(strategyCycleStore).findVrDetail(VR_CYCLE.id());
        verify(strategyStore).findVrDetail(STRATEGY_VERSION_ID);
        verify(orderStore).sumFilledBuyAmountByCycleId(VR_CYCLE.id());
        // buildOrders에 currentPrice 전달 확인
        verify(vrStrategy).buildOrders(any(VrPosition.class), eq(StrategyTicker.SOXL), eq(CURRENT_PRICE), any(LocalDate.class));
    }

    @Test
    @DisplayName("VR 전략 — opening position deposit으로 pool limit을 계산한다")
    void compute_vrStrategy_derivesPoolLimitFromOpeningPositionDeposit() {
        StrategyCycle rolloverCycle = aStrategyCycle()
                .strategyId(VR_STRATEGY.id())
                .strategyVersionId(STRATEGY_VERSION_ID)
                .startAmount(new BigDecimal("1600.00"))
                .startDate(VR_START_DATE)
                .build();
        StrategyCycleVrDetail cycleVr = new StrategyCycleVrDetail(
                rolloverCycle.id(), new BigDecimal("1000.00"), 10, new BigDecimal("0.50"), 0L);
        StrategyVrDetail vrDetail = new StrategyVrDetail(STRATEGY_VERSION_ID, 4, new BigDecimal("15.00"), 0,
                10, 52, 26, 10, new BigDecimal("0.75"), 52, 26, new BigDecimal("0.75"));
        CyclePosition openingPosition = CyclePosition.cycleStartSnapshot(
                rolloverCycle.id(), new BigDecimal("1000.00"), new BigDecimal("120.00"));

        when(strategyCycleStore.findVrDetail(rolloverCycle.id())).thenReturn(Optional.of(cycleVr));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(vrDetail));
        when(cyclePositionStore.findFirstOne(rolloverCycle.id())).thenReturn(Optional.of(openingPosition));
        when(orderStore.sumFilledBuyAmountByCycleId(rolloverCycle.id())).thenReturn(BigDecimal.ZERO);
        when(vrStrategy.buildOrders(any(VrPosition.class), eq(StrategyTicker.SOXL), any(), any()))
                .thenReturn(List.of());

        computer.compute(BALANCE, null,
                new PlanRequest(VR_STRATEGY, rolloverCycle, VR_TRADE_DATE, null, CURRENT_PRICE, null, null));

        var captor = org.mockito.ArgumentCaptor.forClass(VrPosition.class);
        verify(vrStrategy).buildOrders(captor.capture(), eq(StrategyTicker.SOXL), eq(CURRENT_PRICE), eq(VR_TRADE_DATE));
        assertThat(captor.getValue().poolLimit()).isEqualByComparingTo("500.00");
    }

    @Test
    @DisplayName("VR 전략 — 개장 행에 in-place로 들어간 현금 추가·인출은 이번 사이클 pool limit에 넣지 않는다(롤오버 당일도 다음 날과 같은 규칙)")
    void compute_vrStrategy_cashAdjustmentOnOpeningRow_doesNotChangePoolLimit() {
        StrategyCycle rolloverCycle = aStrategyCycle()
                .strategyId(VR_STRATEGY.id())
                .strategyVersionId(STRATEGY_VERSION_ID)
                .startAmount(new BigDecimal("1600.00"))
                .startDate(VR_START_DATE)
                .build();
        StrategyCycleVrDetail cycleVr = new StrategyCycleVrDetail(
                rolloverCycle.id(), new BigDecimal("1000.00"), 10, new BigDecimal("0.50"), 0L);
        StrategyVrDetail vrDetail = new StrategyVrDetail(STRATEGY_VERSION_ID, 4, new BigDecimal("15.00"), 0,
                10, 52, 26, 10, new BigDecimal("0.75"), 52, 26, new BigDecimal("0.75"));
        // 롤오버 당일: 개장 예수금 1,000 + 추가 700 − 인출 200 이 개장 행(유일한 행)에 바로 반영돼 1,500
        UUID openingRowId = UUID.randomUUID();
        CyclePosition openingRow = aCyclePosition().id(openingRowId).strategyCycleId(rolloverCycle.id())
                .deposit(new BigDecimal("1500.00")).closingPrice(new BigDecimal("120.00")).holdings(BigDecimal.ZERO).build();
        java.time.Instant at = java.time.Instant.parse("2026-12-12T00:00:00Z");
        List<CycleCapitalEvent> events = List.of(
                new CycleCapitalEvent(UUID.randomUUID(), rolloverCycle.id(), openingRowId, CycleCapitalEvent.Kind.INJECT,
                        new BigDecimal("700.00"), BigDecimal.ZERO, new BigDecimal("700.00"), at),
                new CycleCapitalEvent(UUID.randomUUID(), rolloverCycle.id(), openingRowId, CycleCapitalEvent.Kind.WITHDRAW,
                        new BigDecimal("-200.00"), BigDecimal.ZERO, new BigDecimal("-200.00"), at),
                // 다음 날 행에 들어간 조정은 개장 행 예수금을 바꾸지 않았으므로 되돌리지 않는다
                new CycleCapitalEvent(UUID.randomUUID(), rolloverCycle.id(), UUID.randomUUID(), CycleCapitalEvent.Kind.INJECT,
                        new BigDecimal("300.00"), BigDecimal.ZERO, new BigDecimal("300.00"), at));

        when(strategyCycleStore.findVrDetail(rolloverCycle.id())).thenReturn(Optional.of(cycleVr));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(vrDetail));
        when(cyclePositionStore.findFirstOne(rolloverCycle.id())).thenReturn(Optional.of(openingRow));
        lenient().when(strategyCycleStore.findCapitalEvents(List.of(rolloverCycle.id()))).thenReturn(events);
        when(orderStore.sumFilledBuyAmountByCycleId(rolloverCycle.id())).thenReturn(BigDecimal.ZERO);
        when(vrStrategy.buildOrders(any(VrPosition.class), eq(StrategyTicker.SOXL), any(), any()))
                .thenReturn(List.of());

        computer.compute(BALANCE, null,
                new PlanRequest(VR_STRATEGY, rolloverCycle, VR_TRADE_DATE, null, CURRENT_PRICE, null, null));

        var captor = org.mockito.ArgumentCaptor.forClass(VrPosition.class);
        verify(vrStrategy).buildOrders(captor.capture(), eq(StrategyTicker.SOXL), eq(CURRENT_PRICE), eq(VR_TRADE_DATE));
        assertThat(captor.getValue().poolLimit()).isEqualByComparingTo("500.00"); // (1,500 − 700 + 200) × 0.5
    }

    @Test
    @DisplayName("VR 전략 — 사이클 시작 전에 개장 행에 들어간 현금 추가는 첫 사이클 매수 한도에 그대로 잡힌다")
    void compute_vrStrategy_cashAddedBeforeStart_countsInFirstPoolLimit() {
        StrategyCycle firstCycle = aStrategyCycle()
                .strategyId(VR_STRATEGY.id())
                .strategyVersionId(STRATEGY_VERSION_ID)
                .startAmount(new BigDecimal("16000.00"))
                .startDate(VR_START_DATE)
                .build();
        StrategyCycleVrDetail cycleVr = new StrategyCycleVrDetail(
                firstCycle.id(), new BigDecimal("10000.00"), 10, new BigDecimal("0.50"), 0L);
        StrategyVrDetail vrDetail = new StrategyVrDetail(STRATEGY_VERSION_ID, 4, new BigDecimal("15.00"), 0,
                10, 52, 26, 10, new BigDecimal("0.75"), 52, 26, new BigDecimal("0.75"));
        // 등록 1만 → 첫 거래 전 5천 추가 → 시작 뒤 1천 추가: 모두 개장 행(유일한 행)에 들어가 16,000
        UUID openingRowId = UUID.randomUUID();
        CyclePosition openingRow = aCyclePosition().id(openingRowId).strategyCycleId(firstCycle.id())
                .deposit(new BigDecimal("16000.00")).closingPrice(new BigDecimal("120.00")).holdings(BigDecimal.ZERO).build();
        java.time.Instant beforeStart = java.time.Instant.parse("2026-07-05T03:00:00Z"); // KST 7-5 12:00 → 거래일 7-6(시작예정일) = 시작 전
        java.time.Instant afterStart = java.time.Instant.parse("2026-07-08T03:00:00Z");  // KST 7-8 12:00 → 거래일 7-9 = 시작 후
        List<CycleCapitalEvent> events = List.of(
                new CycleCapitalEvent(UUID.randomUUID(), firstCycle.id(), openingRowId, CycleCapitalEvent.Kind.INJECT,
                        new BigDecimal("5000.00"), BigDecimal.ZERO, new BigDecimal("5000.00"), beforeStart),
                new CycleCapitalEvent(UUID.randomUUID(), firstCycle.id(), openingRowId, CycleCapitalEvent.Kind.INJECT,
                        new BigDecimal("1000.00"), BigDecimal.ZERO, new BigDecimal("1000.00"), afterStart));

        when(strategyCycleStore.findVrDetail(firstCycle.id())).thenReturn(Optional.of(cycleVr));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(vrDetail));
        when(cyclePositionStore.findFirstOne(firstCycle.id())).thenReturn(Optional.of(openingRow));
        when(strategyCycleStore.findCapitalEvents(List.of(firstCycle.id()))).thenReturn(events);
        when(orderStore.sumFilledBuyAmountByCycleId(firstCycle.id())).thenReturn(BigDecimal.ZERO);
        when(vrStrategy.buildOrders(any(VrPosition.class), eq(StrategyTicker.SOXL), any(), any()))
                .thenReturn(List.of());

        computer.compute(BALANCE, null,
                new PlanRequest(VR_STRATEGY, firstCycle, VR_TRADE_DATE, null, CURRENT_PRICE, null, null));

        var captor = org.mockito.ArgumentCaptor.forClass(VrPosition.class);
        verify(vrStrategy).buildOrders(captor.capture(), eq(StrategyTicker.SOXL), eq(CURRENT_PRICE), eq(VR_TRADE_DATE));
        assertThat(captor.getValue().poolLimit()).isEqualByComparingTo("7500.00"); // (16,000 − 시작 후 1,000) × 0.5
    }

    @Test
    @DisplayName("VR 전략 — 시작일 당일 조정을 분류할 시장 세션 행이 없어도 주문 계산이 실패하지 않는다(04:30 KST 경계로 폴백)")
    void compute_vrStrategy_startDayCashEvent_missingMarketSession_fallsBack() {
        StrategyCycle firstCycle = aStrategyCycle()
                .strategyId(VR_STRATEGY.id())
                .strategyVersionId(STRATEGY_VERSION_ID)
                .startAmount(new BigDecimal("16000.00"))
                .startDate(VR_START_DATE)
                .build();
        StrategyCycleVrDetail cycleVr = new StrategyCycleVrDetail(
                firstCycle.id(), new BigDecimal("10000.00"), 10, new BigDecimal("0.50"), 0L);
        StrategyVrDetail vrDetail = new StrategyVrDetail(STRATEGY_VERSION_ID, 4, new BigDecimal("15.00"), 0,
                10, 52, 26, 10, new BigDecimal("0.75"), 52, 26, new BigDecimal("0.75"));
        UUID openingRowId = UUID.randomUUID();
        CyclePosition openingRow = aCyclePosition().id(openingRowId).strategyCycleId(firstCycle.id())
                .deposit(new BigDecimal("16000.00")).closingPrice(new BigDecimal("120.00")).holdings(BigDecimal.ZERO).build();
        java.time.Instant startDayEarly = VR_START_DATE.atTime(3, 0).atZone(com.kista.shared.platform.time.TimeZones.KST).toInstant(); // 04:30 전 → 시작 전
        java.time.Instant startDayLate = VR_START_DATE.atTime(12, 0).atZone(com.kista.shared.platform.time.TimeZones.KST).toInstant(); // 04:30 뒤 → 시작 후
        List<CycleCapitalEvent> events = List.of(
                new CycleCapitalEvent(UUID.randomUUID(), firstCycle.id(), openingRowId, CycleCapitalEvent.Kind.INJECT,
                        new BigDecimal("5000.00"), BigDecimal.ZERO, new BigDecimal("5000.00"), startDayEarly),
                new CycleCapitalEvent(UUID.randomUUID(), firstCycle.id(), openingRowId, CycleCapitalEvent.Kind.INJECT,
                        new BigDecimal("1000.00"), BigDecimal.ZERO, new BigDecimal("1000.00"), startDayLate));

        when(strategyCycleStore.findVrDetail(firstCycle.id())).thenReturn(Optional.of(cycleVr));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(vrDetail));
        when(cyclePositionStore.findFirstOne(firstCycle.id())).thenReturn(Optional.of(openingRow));
        when(strategyCycleStore.findCapitalEvents(List.of(firstCycle.id()))).thenReturn(events);
        when(orderStore.sumFilledBuyAmountByCycleId(firstCycle.id())).thenReturn(BigDecimal.ZERO);
        when(marketCalendarPort.findSession(VR_START_DATE)).thenThrow(new IllegalStateException("시장 세션 미적재: " + VR_START_DATE));
        when(vrStrategy.buildOrders(any(VrPosition.class), eq(StrategyTicker.SOXL), any(), any()))
                .thenReturn(List.of());

        computer.compute(BALANCE, null,
                new PlanRequest(VR_STRATEGY, firstCycle, VR_TRADE_DATE, null, CURRENT_PRICE, null, null));

        var captor = org.mockito.ArgumentCaptor.forClass(VrPosition.class);
        verify(vrStrategy).buildOrders(captor.capture(), eq(StrategyTicker.SOXL), eq(CURRENT_PRICE), eq(VR_TRADE_DATE));
        assertThat(captor.getValue().poolLimit()).isEqualByComparingTo("7500.00"); // (16,000 − 시작 후 1,000) × 0.5
        verify(marketCalendarPort, times(1)).findSession(VR_START_DATE); // 두 조정이 같은 날 → 세션 한 번
    }

    @Test
    @DisplayName("VR 전략 — opening pool limit의 0.005 센트를 HALF_UP으로 반올림한다")
    void compute_vrStrategy_roundsFractionalCentPoolLimitHalfUp() {
        StrategyCycle rolloverCycle = aStrategyCycle()
                .strategyId(VR_STRATEGY.id())
                .strategyVersionId(STRATEGY_VERSION_ID)
                .startAmount(new BigDecimal("1600.00"))
                .startDate(VR_START_DATE)
                .build();
        StrategyCycleVrDetail cycleVr = new StrategyCycleVrDetail(
                rolloverCycle.id(), new BigDecimal("1000.00"), 10, new BigDecimal("0.50"), 0L);
        StrategyVrDetail vrDetail = new StrategyVrDetail(STRATEGY_VERSION_ID, 4, new BigDecimal("15.00"), 0,
                10, 52, 26, 10, new BigDecimal("0.75"), 52, 26, new BigDecimal("0.75"));
        CyclePosition openingPosition = CyclePosition.cycleStartSnapshot(
                rolloverCycle.id(), new BigDecimal("1000.01"), new BigDecimal("120.00"));

        when(strategyCycleStore.findVrDetail(rolloverCycle.id())).thenReturn(Optional.of(cycleVr));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(vrDetail));
        when(cyclePositionStore.findFirstOne(rolloverCycle.id())).thenReturn(Optional.of(openingPosition));
        when(orderStore.sumFilledBuyAmountByCycleId(rolloverCycle.id())).thenReturn(BigDecimal.ZERO);
        when(vrStrategy.buildOrders(any(VrPosition.class), eq(StrategyTicker.SOXL), any(), any()))
                .thenReturn(List.of());

        computer.compute(BALANCE, null,
                new PlanRequest(VR_STRATEGY, rolloverCycle, VR_TRADE_DATE, null, CURRENT_PRICE, null, null));

        var captor = org.mockito.ArgumentCaptor.forClass(VrPosition.class);
        verify(vrStrategy).buildOrders(captor.capture(), eq(StrategyTicker.SOXL), eq(CURRENT_PRICE), eq(VR_TRADE_DATE));
        assertThat(captor.getValue().poolLimit()).isEqualByComparingTo("500.01");
        assertThat(captor.getValue().poolLimit().scale()).isEqualTo(2);
    }

    @Test
    @DisplayName("VR 전략 — opening position이 없으면 pool limit을 계산하지 않고 실패한다")
    void compute_vrStrategy_openingPositionMissing_throwsIllegalState() {
        StrategyCycleVrDetail cycleVr = new StrategyCycleVrDetail(
                VR_CYCLE.id(), new BigDecimal("1000.00"), 10, new BigDecimal("0.50"), 0L);
        StrategyVrDetail vrDetail = new StrategyVrDetail(STRATEGY_VERSION_ID, 4, new BigDecimal("15.00"), 0,
                10, 52, 26, 10, new BigDecimal("0.75"), 52, 26, new BigDecimal("0.75"));
        when(strategyCycleStore.findVrDetail(VR_CYCLE.id())).thenReturn(Optional.of(cycleVr));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(vrDetail));
        when(cyclePositionStore.findFirstOne(VR_CYCLE.id())).thenReturn(Optional.empty());

        assertThatThrownBy(() ->
                computer.compute(BALANCE, null,
                new PlanRequest(VR_STRATEGY, VR_CYCLE, LocalDate.now(), null, CURRENT_PRICE, null, null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("VR 시작 포지션이 없습니다.");
    }

    @Test
    @DisplayName("VR 사이클 상세 미존재 시 IllegalStateException — fail-fast")
    void compute_vrStrategy_cycleVrMissing_throwsIllegalState() {
        when(strategyCycleStore.findVrDetail(VR_CYCLE.id())).thenReturn(Optional.empty());

        assertThatThrownBy(() ->
                computer.compute(BALANCE, null,
                new PlanRequest(VR_STRATEGY, VR_CYCLE, LocalDate.now(), null, CURRENT_PRICE, null, null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("VR 사이클 상세가 없습니다.");
    }

    @Test
    @DisplayName("VR 전략 버전 상세 미존재 시 IllegalStateException — fail-fast")
    void compute_vrStrategy_vrDetailMissing_throwsIllegalState() {
        StrategyCycleVrDetail cycleVr = new StrategyCycleVrDetail(
                VR_CYCLE.id(), new BigDecimal("1000.00"), 10, new BigDecimal("2500.00"), 0L);
        when(strategyCycleStore.findVrDetail(VR_CYCLE.id())).thenReturn(Optional.of(cycleVr));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.empty());

        assertThatThrownBy(() ->
                computer.compute(BALANCE, null,
                new PlanRequest(VR_STRATEGY, VR_CYCLE, LocalDate.now(), null, CURRENT_PRICE, null, null)))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("VR 전략 버전 상세가 없습니다.");
    }

    @Test
    @DisplayName("INFINITE 전략 — VR 포트 미호출 (비VR 경로 무회귀)")
    void compute_infiniteStrategy_doesNotCallVrPorts() {
        when(infiniteStrategy.buildOrders(any(InfinitePosition.class), any(LocalDate.class)))
                .thenReturn(List.of());

        computer.compute(BALANCE, null,
                new PlanRequest(INFINITE_STRATEGY, INFINITE_CYCLE, LocalDate.now(), new BigDecimal("20.00"), CURRENT_PRICE, null, null));

        // VR 전용 포트 미호출 확인
        verify(strategyCycleStore, never()).findVrDetail(any());
        verify(strategyStore, never()).findVrDetail(any());
        verify(orderStore, never()).sumFilledBuyAmountByCycleId(any());
    }

    @Test
    @DisplayName("INFINITE 리버스모드 2일차 — 별지점 창은 상세 있는 포지션 조회(수동 보정 행 제외)를 쓴다")
    void compute_infiniteReverse_starPointUsesDetailBackedPositions() {
        UUID cycleId = INFINITE_CYCLE.id();
        when(cyclePositionStore.findLatestInfiniteDetails(cycleId, 2)).thenReturn(List.of(
                new com.kista.tradingcore.trading.domain.model.CyclePositionInfiniteDetail(UUID.randomUUID(), true),
                new com.kista.tradingcore.trading.domain.model.CyclePositionInfiniteDetail(UUID.randomUUID(), true)));
        when(cyclePositionStore.findLatestWithInfiniteDetailByCycleId(cycleId, 5)).thenReturn(List.of());

        computer.compute(BALANCE, null,
                new PlanRequest(INFINITE_STRATEGY, INFINITE_CYCLE, LocalDate.now(), new BigDecimal("20.00"), CURRENT_PRICE, null, null));

        verify(cyclePositionStore).findLatestWithInfiniteDetailByCycleId(cycleId, 5);
        verify(cyclePositionStore, never()).findLatestByCycleId(any(), anyInt());
    }

    // ── plan() 경유 생성 시점 cap 미적용 통합 검증 (real VrStrategy) ──────────────

    @Test
    @DisplayName("VR plan() 경유 — 생성 시점 가격 캡 미적용 (rung 단가가 currentPrice 기준 cap을 초과해도 그대로 유지)")
    void compute_vrStrategy_doesNotCapAtPlanTime() {
        // 실제 VrStrategy + VrCycleOrderStrategy 조립 (mock stub 없음)
        // VR 생성 시점 cap을 제거하고 접수 전 VrCycleOrderStrategy.capBuyOrders()로 이전 — plan()은 더 이상 캡을 적용하지 않는다
        VrStrategy realVrStrategy = new VrStrategy();
        VrCycleOrderStrategy realVrCycleStrategy = new VrCycleOrderStrategy(realVrStrategy);
        CycleOrderStrategies realCycleStrategies = new CycleOrderStrategies(List.of(realVrCycleStrategy));
        CycleOrderComputer realComputer = TestCycleOrderComputers.create(
                realCycleStrategies, cyclePositionStore,
                strategyStore, strategyCycleStore, orderStore, alpaca, marketCalendarPort);

        // 가격 캡 트리거 픽스처:
        // holdings=1, value=10000, bandWidth=15% → lowerBand=8500, buyPrice(m=1) = 8500/1 = 8500
        // currentPrice=700 → PriceCapPolicy 기준 cap = 700×1.05 = 735.00 (8500 > 735)
        // deposit을 충분히 크게 둬(예산 부족으로 rung 자체가 제외되지 않도록) 순수 cap 미적용 여부만 검증
        BigDecimal currentPrice = new BigDecimal("700.00");
        BigDecimal cap = PriceCapPolicy.capFor(currentPrice); // 735.00
        AccountBalance balance = new AccountBalance(1, new BigDecimal("100.00"), new BigDecimal("100000.00"));
        StrategyCycleVrDetail cycleVr = new StrategyCycleVrDetail(
                VR_CYCLE.id(), new BigDecimal("10000.00"), 10, new BigDecimal("5000.00"), 0L);
        StrategyVrDetail vrDetail = new StrategyVrDetail(STRATEGY_VERSION_ID, 4, new BigDecimal("15.00"), 0,
                10, 52, 26, 10, new BigDecimal("0.75"), 52, 26, new BigDecimal("0.75"));

        when(strategyCycleStore.findVrDetail(VR_CYCLE.id())).thenReturn(Optional.of(cycleVr));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(vrDetail));
        when(orderStore.sumFilledBuyAmountByCycleId(VR_CYCLE.id())).thenReturn(BigDecimal.ZERO);

        Optional<CycleOrderStrategy.OrderPlan> planOpt = realComputer.compute(balance, null,
                new PlanRequest(VR_STRATEGY, VR_CYCLE, LocalDate.now(), null, currentPrice, null, null));

        assertThat(planOpt).isPresent();
        // vrPosition도 함께 실려 있어야 VrCycleOrderStrategy.capBuyOrders()의 접수 전 보정이 가능하다
        assertThat(planOpt.get().state()).isInstanceOf(VrPosition.class);
        List<PlannedOrder> buyOrders = planOpt.get().orders().stream()
                .filter(o -> o.direction() == OrderDirection.BUY)
                .toList();
        // holdings=1이므로 매수 주문이 생성됨
        assertThat(buyOrders).isNotEmpty();
        // 첫 rung 가격(8500.00)이 cap(735.00)을 초과한 원가 그대로 유지 — plan() 단계에서 캡이 적용되지 않았다는 증거
        assertThat(buyOrders.getFirst().price()).isEqualByComparingTo("8500.00");
        assertThat(buyOrders.getFirst().price()).isGreaterThan(cap);
    }

    @Test
    @DisplayName("VR currentPrice null — buildOrders에도 null 전달 (캡 미적용)")
    void compute_vrStrategy_nullCurrentPrice_passesNullToBuildOrders() {
        StrategyCycleVrDetail cycleVr = new StrategyCycleVrDetail(
                VR_CYCLE.id(), new BigDecimal("1000.00"), 10, new BigDecimal("2500.00"), 0L);
        StrategyVrDetail vrDetail = new StrategyVrDetail(STRATEGY_VERSION_ID, 4, new BigDecimal("15.00"), 0,
                10, 52, 26, 10, new BigDecimal("0.75"), 52, 26, new BigDecimal("0.75"));

        when(strategyCycleStore.findVrDetail(VR_CYCLE.id())).thenReturn(Optional.of(cycleVr));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(vrDetail));
        when(orderStore.sumFilledBuyAmountByCycleId(VR_CYCLE.id())).thenReturn(BigDecimal.ZERO);
        when(vrStrategy.buildOrders(any(VrPosition.class), eq(StrategyTicker.SOXL), any(), any()))
                .thenReturn(List.of());

        // currentPrice=null (preview 경로)
        computer.compute(BALANCE, null,
                new PlanRequest(VR_STRATEGY, VR_CYCLE, LocalDate.now(), null, null, null, null));

        // buildOrders에 currentPrice=null 전달 확인
        verify(vrStrategy).buildOrders(any(VrPosition.class), eq(StrategyTicker.SOXL), isNull(), any(LocalDate.class));
    }

    @Test
    @DisplayName("VR preview — currentPrice가 없으면 prevClosePrice를 주문 기준가격으로 전달한다")
    void compute_vrStrategy_previewUsesPrevCloseAsReferencePrice() {
        StrategyCycleVrDetail cycleVr = new StrategyCycleVrDetail(
                VR_CYCLE.id(), BigDecimal.ZERO, 10, BigDecimal.ZERO, 0L);
        StrategyVrDetail vrDetail = new StrategyVrDetail(STRATEGY_VERSION_ID, 4, new BigDecimal("15.00"), 200,
                10, 52, 26, 10, new BigDecimal("0.75"), 52, 26, new BigDecimal("0.75"));
        BigDecimal prevClosePrice = new BigDecimal("100.00");

        when(strategyCycleStore.findVrDetail(VR_CYCLE.id())).thenReturn(Optional.of(cycleVr));
        when(strategyStore.findVrDetail(STRATEGY_VERSION_ID)).thenReturn(Optional.of(vrDetail));
        when(orderStore.sumFilledBuyAmountByCycleId(VR_CYCLE.id())).thenReturn(BigDecimal.ZERO);
        when(vrStrategy.buildOrders(any(VrPosition.class), eq(StrategyTicker.SOXL), any(), any()))
                .thenReturn(List.of());

        computer.compute(BALANCE, null,
                new PlanRequest(VR_STRATEGY, VR_CYCLE, LocalDate.now(), prevClosePrice, null, null, null));

        verify(vrStrategy).buildOrders(any(VrPosition.class), eq(StrategyTicker.SOXL), eq(prevClosePrice), any(LocalDate.class));
    }

    @Test
    @DisplayName("INFINITE 리버스모드 2일차 — 별지점은 최근 종가 평균을 USD 센트로 HALF_UP 반올림한다")
    void compute_infiniteReverse_starPointRoundedToCents() {
        UUID cycleId = INFINITE_CYCLE.id();
        when(cyclePositionStore.findLatestInfiniteDetails(cycleId, 2)).thenReturn(List.of(
                new CyclePositionInfiniteDetail(UUID.randomUUID(), true),
                new CyclePositionInfiniteDetail(UUID.randomUUID(), true)));
        // 종가 (10.00 + 10.00 + 10.01) ÷ 3 = 10.00333 → 10.00
        when(cyclePositionStore.findLatestWithInfiniteDetailByCycleId(cycleId, 5)).thenReturn(List.of(
                aCyclePosition()
                        .strategyCycleId(cycleId)
                        .deposit(BigDecimal.ONE)
                        .closingPrice(new BigDecimal("10.00"))
                        .holdings(BigDecimal.ZERO)
                        .build(),
                aCyclePosition()
                        .strategyCycleId(cycleId)
                        .deposit(BigDecimal.ONE)
                        .closingPrice(new BigDecimal("10.00"))
                        .holdings(BigDecimal.ZERO)
                        .build(),
                aCyclePosition()
                        .strategyCycleId(cycleId)
                        .deposit(BigDecimal.ONE)
                        .closingPrice(new BigDecimal("10.01"))
                        .holdings(BigDecimal.ZERO)
                        .build()));
        ReverseInfiniteStrategy reverseStrategy = mock(ReverseInfiniteStrategy.class);
        CycleOrderComputer reverseComputer = TestCycleOrderComputers.create(
                new CycleOrderStrategies(List.of(new InfiniteCycleOrderStrategy(infiniteStrategy, reverseStrategy))),
                cyclePositionStore, strategyStore,
                strategyCycleStore, orderStore, alpaca, marketCalendarPort);

        reverseComputer.compute(BALANCE, null,
                new PlanRequest(INFINITE_STRATEGY, INFINITE_CYCLE, LocalDate.now(), new BigDecimal("20.00"), CURRENT_PRICE, null, null));

        var captor = org.mockito.ArgumentCaptor.forClass(ReverseModePosition.class);
        verify(reverseStrategy).buildOrders(captor.capture(), any(LocalDate.class));
        assertThat(captor.getValue().starPointPrice()).isEqualTo(new BigDecimal("10.00"));
    }

    static final LocalDate STAR_TRADE_DATE = LocalDate.of(2026, 7, 10);

    // 리버스 2일차 상태로 stub하고 computer.compute를 실행해 전략에 넘어간 별지점을 돌려준다
    private BigDecimal starPointOfReverseDay2(boolean ledgerHasRows) {
        UUID cycleId = INFINITE_CYCLE.id();
        if (ledgerHasRows) {
            // 원장 행 평균 = 10.00 (일봉 평균과 다르게 잡는다)
            lenient().when(cyclePositionStore.findLatestWithInfiniteDetailByCycleId(cycleId, 5)).thenReturn(List.of(
                    aCyclePosition()
                            .strategyCycleId(cycleId)
                            .deposit(BigDecimal.ONE)
                            .closingPrice(new BigDecimal("10.00"))
                            .holdings(BigDecimal.ZERO)
                            .build()));
        }
        return starPointOfReverseDay2(List.of());
    }

    private BigDecimal starPointOfReverseDay2(List<Order> stored) {
        UUID cycleId = INFINITE_CYCLE.id();
        when(cyclePositionStore.findLatestInfiniteDetails(cycleId, 2)).thenReturn(List.of(
                new CyclePositionInfiniteDetail(UUID.randomUUID(), true),
                new CyclePositionInfiniteDetail(UUID.randomUUID(), true)));
        lenient().when(orderStore.findPlannedOrPlacedByCycleAndDate(cycleId, STAR_TRADE_DATE)).thenReturn(stored);
        ReverseInfiniteStrategy reverseStrategy = mock(ReverseInfiniteStrategy.class);
        CycleOrderComputer reverseComputer = TestCycleOrderComputers.create(
                new CycleOrderStrategies(List.of(new InfiniteCycleOrderStrategy(infiniteStrategy, reverseStrategy))),
                cyclePositionStore, strategyStore,
                strategyCycleStore, orderStore, alpaca, marketCalendarPort, splitStore);
        reverseComputer.compute(BALANCE, null,
                new PlanRequest(INFINITE_STRATEGY, INFINITE_CYCLE, STAR_TRADE_DATE, new BigDecimal("20.00"), CURRENT_PRICE, null, null));
        var captor = org.mockito.ArgumentCaptor.forClass(ReverseModePosition.class);
        verify(reverseStrategy).buildOrders(captor.capture(), any(LocalDate.class));
        return captor.getValue().starPointPrice();
    }

    private static List<com.kista.tradingcore.broker.domain.model.BrokerCandle> candles(String... closes) {
        return java.util.Arrays.stream(closes).map(c -> new com.kista.tradingcore.broker.domain.model.BrokerCandle(
                STAR_TRADE_DATE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, new BigDecimal(c), 0L)).toList();
    }

    @Test
    @DisplayName("리버스 2일차 — 별지점은 직전 5거래일 분할 조정 일봉 종가 평균이고 원장 행 평균이 아니다")
    void starPoint_usesAlpacaDailyCloses() {
        // 세션일은 usSessionDateOf 결과여야 한다(거래일-1 직접 계산이 아님) — 일부러 다른 날짜를 돌려준다
        when(marketCalendarPort.usSessionDateOf(STAR_TRADE_DATE)).thenReturn(STAR_TRADE_DATE.minusDays(3));
        var query = com.kista.tradingcore.broker.domain.model.DailyCandleQuery.lastBefore(
                STAR_TRADE_DATE.minusDays(3), 5, com.kista.tradingcore.broker.domain.model.DailyCandleQuery.Adjustment.SPLIT);
        when(alpaca.dailyCandles("SOXL", query)).thenReturn(candles("20.00", "21.00", "22.00", "23.00", "24.00"));

        assertThat(starPointOfReverseDay2(true)).isEqualTo(new BigDecimal("22.00"));
        verify(alpaca).dailyCandles("SOXL", query);
    }

    @Test
    @DisplayName("리버스 2일차 — 일봉 조회가 예외면 원장 행 평균으로 대체한다")
    void starPoint_fallsBackToLedgerOnFailure() {
        when(alpaca.dailyCandles(any(), any())).thenThrow(new IllegalStateException("alpaca down"));

        assertThat(starPointOfReverseDay2(true)).isEqualTo(new BigDecimal("10.00"));
    }

    @Test
    @DisplayName("리버스 2일차 — 일봉이 5개 미만이면 원장 행 평균으로 대체한다")
    void starPoint_fallsBackToLedgerWhenFewerThanFive() {
        when(alpaca.dailyCandles(any(), any())).thenReturn(candles("20.00", "21.00", "22.00", "23.00"));

        assertThat(starPointOfReverseDay2(true)).isEqualTo(new BigDecimal("10.00"));
    }

    // ── 주식분할을 걸치는 원장 대체 ──

    // 반영이 끝난 분할과 그 환산 행 — positionId가 null이면 보유 0·종가 없음이라 행을 만들지 않은 반영이다
    private static Map.Entry<StockSplit, SplitApplication> applied(LocalDate exDate, int from, int to, UUID positionId) {
        StockSplit split = new StockSplit(UUID.randomUUID(), com.kista.shared.kernel.StrategyTicker.SOXL, exDate,
                new SplitRatio(BigDecimal.valueOf(from), BigDecimal.valueOf(to)), StockSplitSource.ADMIN, null, StockSplitStatus.DETECTED);
        // 앱 시계(appliedAt)는 DB 시각과 비교하면 안 된다 — 일부러 먼 과거로 둔다
        return Map.entry(split, new SplitApplication(UUID.randomUUID(), INFINITE_STRATEGY.id(), split.id(), INFINITE_CYCLE.id(), positionId, null,
                SplitApplicationStatus.APPLIED, null, null, null, Instant.EPOCH));
    }

    private static CyclePosition ledgerRow(String close, String createdAt) {
        return aCyclePosition().strategyCycleId(INFINITE_CYCLE.id()).deposit(BigDecimal.ONE).closingPrice(new BigDecimal(close))
                .holdings(BigDecimal.TEN).createdAt(Instant.parse(createdAt)).build();
    }

    private void givenLedgerFallback(CyclePosition... rows) {
        when(alpaca.dailyCandles(any(), any())).thenThrow(new IllegalStateException("alpaca down"));
        when(cyclePositionStore.findLatestWithInfiniteDetailByCycleId(eq(INFINITE_CYCLE.id()), anyInt()))
                .thenAnswer(inv -> List.of(rows).subList(0, Math.min(rows.length, inv.<Integer>getArgument(1))));
    }

    @Test
    void 별지점_원장_대체는_환산_전_행을_비율로_나눈다() {
        CyclePosition conversion = ledgerRow("50.00", "2026-07-08T12:00:00Z");
        givenLedgerFallback(ledgerRow("50.00", "2026-07-08T21:00:00Z"), ledgerRow("100.00", "2026-07-07T21:00:00Z"),
                ledgerRow("100.00", "2026-07-06T21:00:00Z"), ledgerRow("100.00", "2026-07-03T21:00:00Z"), ledgerRow("100.00", "2026-07-02T21:00:00Z"));
        when(splitStore.findAppliedByStrategyId(INFINITE_STRATEGY.id())).thenReturn(Map.ofEntries(applied(LocalDate.of(2026, 7, 8), 1, 2, conversion.id())));
        when(cyclePositionStore.findByIds(List.of(conversion.id()))).thenReturn(List.of(conversion));

        assertThat(starPointOfReverseDay2(List.of())).isEqualTo(new BigDecimal("50.00"));
    }

    // 투자금 조정이 환산 행에 상세를 붙이면 환산 행도 읽힌다 — 직전 리포트 행과 같은 날의 종가라 빼고 그만큼 앞의 행을 더 읽는다
    @Test
    void 별지점_원장_대체는_환산_행을_세지_않는다() {
        CyclePosition conversion = ledgerRow("50.00", "2026-07-08T12:00:00Z");
        givenLedgerFallback(conversion, ledgerRow("100.00", "2026-07-07T21:00:00Z"), ledgerRow("110.00", "2026-07-06T21:00:00Z"),
                ledgerRow("120.00", "2026-07-03T21:00:00Z"), ledgerRow("130.00", "2026-07-02T21:00:00Z"), ledgerRow("140.00", "2026-07-01T21:00:00Z"),
                ledgerRow("900.00", "2026-06-30T21:00:00Z")); // 여섯 번째 앞 거래일은 창 밖
        when(splitStore.findAppliedByStrategyId(INFINITE_STRATEGY.id())).thenReturn(Map.ofEntries(applied(LocalDate.of(2026, 7, 8), 1, 2, conversion.id())));
        when(cyclePositionStore.findByIds(List.of(conversion.id()))).thenReturn(List.of(conversion));

        assertThat(starPointOfReverseDay2(List.of())).isEqualTo(new BigDecimal("60.00"));
    }

    @Test
    void 별지점_원장_대체는_환산이_여러_번이면_이어서_나눈다() {
        // 1:2 뒤 5:1 병합 — 첫 행은 100 ÷ 2 × 5 = 250, 둘째 행은 50 × 5 = 250, 셋째 행은 그대로
        CyclePosition first = ledgerRow("50.00", "2026-07-06T12:00:00Z");
        CyclePosition second = ledgerRow("250.00", "2026-07-08T12:00:00Z");
        givenLedgerFallback(ledgerRow("251.00", "2026-07-08T21:00:00Z"), ledgerRow("50.00", "2026-07-07T21:00:00Z"), ledgerRow("100.00", "2026-07-03T21:00:00Z"));
        when(splitStore.findAppliedByStrategyId(INFINITE_STRATEGY.id())).thenReturn(Map.ofEntries(
                applied(LocalDate.of(2026, 7, 6), 1, 2, first.id()), applied(LocalDate.of(2026, 7, 8), 5, 1, second.id())));
        when(cyclePositionStore.findByIds(any())).thenReturn(List.of(first, second));

        assertThat(starPointOfReverseDay2(List.of())).isEqualTo(new BigDecimal("250.33"));
    }

    // 보유 0·종가 없음으로 반영한 분할은 환산 행이 없다 — 그 뒤 행만 있으므로 나눌 것도 없다
    @Test
    void 환산_행이_없는_반영은_원장_종가를_바꾸지_않는다() {
        givenLedgerFallback(ledgerRow("50.00", "2026-07-08T21:00:00Z"));
        when(splitStore.findAppliedByStrategyId(INFINITE_STRATEGY.id())).thenReturn(Map.ofEntries(applied(LocalDate.of(2026, 7, 8), 1, 2, null)));

        assertThat(starPointOfReverseDay2(List.of())).isEqualTo(new BigDecimal("50.00"));
    }

    @Test
    @DisplayName("리버스 2일차 — 같은 날 저장된 LOC 매도가 있으면 그 가격이 별지점이고 일봉을 조회하지 않는다")
    void starPoint_reusesStoredSellLegPrice() {
        Order sell = anOrder()
                .accountId(ACCOUNT_ID)
                .strategyCycleId(INFINITE_CYCLE.id())
                .tradeDate(STAR_TRADE_DATE)
                .orderType(com.kista.shared.kernel.OrderType.LOC)
                .timing(com.kista.shared.kernel.OrderTiming.AT_CLOSE)
                .direction(OrderDirection.SELL)
                .orderLeg(ReverseInfiniteStrategy.LOC_SELL_LEG)
                .quantity(BigDecimal.ONE)
                .price(new BigDecimal("25.00"))
                .status(com.kista.tradingcore.trading.domain.model.OrderStatus.PLANNED)
                .build();

        assertThat(starPointOfReverseDay2(List.of(sell))).isEqualTo(new BigDecimal("25.00"));
        verifyNoInteractions(alpaca);
    }

    @Test
    @DisplayName("리버스 첫날 — 일봉을 조회하지 않는다")
    void starPoint_notQueriedOnFirstReverseDay() {
        when(cyclePositionStore.findLatestInfiniteDetails(INFINITE_CYCLE.id(), 2)).thenReturn(List.of(
                new CyclePositionInfiniteDetail(UUID.randomUUID(), true),
                new CyclePositionInfiniteDetail(UUID.randomUUID(), false)));

        computer.compute(BALANCE, null,
                new PlanRequest(INFINITE_STRATEGY, INFINITE_CYCLE, STAR_TRADE_DATE, new BigDecimal("20.00"), CURRENT_PRICE, null, null));

        verifyNoInteractions(alpaca);
    }

    @Test
    @DisplayName("PRIVACY 평가가는 전일종가 — 체결가가 섞일 수 있는 cycle_position 종가는 조회하지 않는다")
    void PRIVACY_평가가는_전일종가() {
        assertThat(privacyValuationPrice(new BigDecimal("99"))).isEqualByComparingTo("99");
        verifyNoInteractions(cyclePositionStore);
    }

    @Test
    @DisplayName("PRIVACY 전일종가가 없으면 대체하지 않는다 — 커널이 배수 산출 불가로 막는다")
    void PRIVACY_전일종가가_없으면_대체하지_않는다() {
        assertThat(privacyValuationPrice(null)).isNull();
        verifyNoInteractions(cyclePositionStore);
    }

    private BigDecimal privacyValuationPrice(BigDecimal prevClose) {
        Strategy privacy = aStrategy().accountId(ACCOUNT_ID).type(StrategyType.PRIVACY).build();
        StrategyCycle cycle = aStrategyCycle()
                .strategyId(privacy.id())
                .strategyVersionId(STRATEGY_VERSION_ID)
                .startAmount(new BigDecimal("5000.00"))
                .startDate(LocalDate.now())
                .build();
        when(mockStrategies.of(StrategyType.PRIVACY)).thenReturn(mockPrivacyOrderStrategy);
        CycleOrderComputer c = TestCycleOrderComputers.create(mockStrategies, cyclePositionStore,
                strategyStore, strategyCycleStore, orderStore, alpaca, marketCalendarPort);

        c.compute(BALANCE, ACCOUNT_ID,
                new PlanRequest(privacy, cycle, LocalDate.now(), prevClose, null, null, null));

        var captor = org.mockito.ArgumentCaptor.forClass(PlanInput.class);
        verify(mockPrivacyOrderStrategy).planChecked(any(), captor.capture());
        return ((PrivacyInput) captor.getValue()).valuationPrice();
    }
}
