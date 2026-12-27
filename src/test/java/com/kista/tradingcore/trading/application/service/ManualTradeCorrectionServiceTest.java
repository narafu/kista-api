package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.Broker;
import com.kista.tradingcore.trading.application.event.CycleCompletedEvent;
import com.kista.tradingcore.account.domain.model.Account;
import com.kista.tradingcore.trading.domain.model.ManualTradeCorrectionCommand;
import com.kista.tradingcore.trading.domain.model.ManualTradeCorrectionResult;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.adapter.out.persistence.TradingBatchRunStore;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.shared.support.FixedClockTestConfig;
import java.time.Clock;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.anAccount;
import static com.kista.tradingcore.support.TradingFixtures.anOrder;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.trading.domain.model.CycleRestartPolicy;
import com.kista.tradingcore.trading.application.event.StrategyCapitalChangedEvent;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.domain.model.MarketSessionTimes;

@ExtendWith(MockitoExtension.class)
class ManualTradeCorrectionServiceTest {

    @Mock AccountPort accountPort;
    @Mock StrategyStore strategyStore;
    @Mock StrategyCycleStore strategyCycleStore;
    @Mock CyclePositionStore cyclePositionStore;
    @Mock OrderStore orderStore;
    @Mock ApplicationEventPublisher eventPublisher;
    @Mock TradingBatchRunStore batchRunStore;
    @Mock MarketCalendarPort marketCalendarPort;
    @Mock SplitGuard splitGuard;
    @Spy Clock clock = FixedClockTestConfig.FIXED; // 2026-01-06 12:00 KST

    @InjectMocks ManualTradeCorrectionService service;

    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID ACCOUNT_ID = UUID.randomUUID();
    private static final UUID STRATEGY_ID = UUID.randomUUID();
    private static final UUID CYCLE_ID = UUID.randomUUID();
    private static final UUID VERSION_ID = UUID.randomUUID();

    @Test
    void correctManualFills_liquidatingSell_savesFilledOrdersAndPausesStrategy() {
        Account account = anAccount()
                .id(ACCOUNT_ID)
                .userId(USER_ID)
                .nickname("TOSS")
                .accountNo("12345678")
                .appKey("app")
                .build();
        Strategy strategy = aStrategy()
                .id(STRATEGY_ID)
                .accountId(ACCOUNT_ID)
                .type(StrategyType.PRIVACY)
                .cycleRestart(CycleRestartPolicy.REINVEST_ALL)
                .build();
        StrategyCycle cycle = aStrategyCycle()
                .id(CYCLE_ID)
                .strategyId(STRATEGY_ID)
                .strategyVersionId(VERSION_ID)
                .startAmount(new BigDecimal("6989.00"))
                .startDate(LocalDate.of(2025, 12, 21))
                .createdAt(Instant.now())
                .build();
        CyclePosition latest = aCyclePosition()
                .strategyCycleId(CYCLE_ID)
                .deposit(new BigDecimal("6665.31"))
                .closingPrice(new BigDecimal("266.65"))
                .avgPrice(new BigDecimal("223.41"))
                .holdings(BigDecimal.valueOf(2))
                .createdAt(Instant.now())
                .build();
        ManualTradeCorrectionCommand command = new ManualTradeCorrectionCommand(
                USER_ID, ACCOUNT_ID, STRATEGY_ID,
                List.of(new ManualTradeCorrectionCommand.Fill(
                        LocalDate.of(2026, 1, 5), OrderDirection.SELL, BigDecimal.valueOf(2),
                        new BigDecimal("267.37"), "MANUAL-1", "manual correction")));

        when(accountPort.findByIdOrThrow(ACCOUNT_ID)).thenReturn(account);
        when(strategyStore.findByIdOrThrow(STRATEGY_ID)).thenReturn(strategy);
        when(strategyCycleStore.requireLatestByStrategyId(STRATEGY_ID)).thenReturn(cycle);
        when(cyclePositionStore.findLatestOne(CYCLE_ID)).thenReturn(Optional.of(latest));

        ManualTradeCorrectionResult result = service.correctManualFills(command);

        assertThat(result.processedCount()).isEqualTo(1);
        assertThat(result.finalHoldings()).isZero();
        assertThat(result.strategyStatus()).isEqualTo(StrategyStatus.PAUSED);
        verify(orderStore).saveAll(any());
        verify(strategyCycleStore).markEnded(CYCLE_ID, new BigDecimal("7200.05"), LocalDate.of(2026, 1, 5));
        verify(strategyStore).updateStatusUnlessArchived(STRATEGY_ID, StrategyStatus.PAUSED);
        // 청산 발생 → 수동 보정 표시를 단 사이클 종료 이벤트 발행(알림이 일시정지를 안내한다)
        verify(eventPublisher).publishEvent(new CycleCompletedEvent(USER_ID, ACCOUNT_ID, account.nickname(),
                strategy.type(), strategy.ticker(), strategy.cycleRestart(), true));
        verify(eventPublisher).publishEvent(any(StrategyCapitalChangedEvent.class)); // stats 캐시 무효화

        ArgumentCaptor<CyclePosition> captor = ArgumentCaptor.forClass(CyclePosition.class);
        verify(cyclePositionStore).save(captor.capture());
        assertThat(captor.getValue().holdings()).isZero();
        assertThat(captor.getValue().deposit()).isEqualByComparingTo("7200.05");
    }

    // ===== 마감 리포트 전 번호 없는 보정 가드 =====

    private static final LocalDate TODAY = LocalDate.now(FixedClockTestConfig.FIXED); // FIXED 시계 = 1/6 12:00 KST(04:30 이후) → 당일 1/6

    private ManualTradeCorrectionCommand guardCommand(LocalDate tradeDate, String externalOrderId) {
        return new ManualTradeCorrectionCommand(USER_ID, ACCOUNT_ID, STRATEGY_ID,
                List.of(new ManualTradeCorrectionCommand.Fill(tradeDate, OrderDirection.SELL, BigDecimal.ONE,
                        new BigDecimal("267.37"), externalOrderId, null)));
    }

    private void stubGuardFixture(List<Order> ordersOnDate) {
        stubGuardFixture(ordersOnDate, Broker.TOSS);
    }

    // 기본 픽스처는 postClose 이전 시각(2026-01-06 04:00 KST)으로 돌려 리포트 창 가드를 통과시킨다 — 번호 없는 보정 가드 테스트용
    private void stubGuardFixture(List<Order> ordersOnDate, Broker broker) {
        stubWindowFixture(ordersOnDate, broker);
        lenient().doReturn(Instant.parse("2026-01-05T19:00:00Z")).when(clock).instant();
    }

    // FIXED 시각(12:00 KST, postClose 이후) 그대로인 픽스처 — 마감 리포트 창 가드 테스트용
    private void stubWindowFixture(List<Order> ordersOnDate, Broker broker) {
        Account account = anAccount()
                .id(ACCOUNT_ID)
                .userId(USER_ID)
                .nickname("TOSS")
                .accountNo("12345678")
                .appKey("app")
                .broker(broker)
                .build();
        Strategy strategy = aStrategy().id(STRATEGY_ID).accountId(ACCOUNT_ID).type(StrategyType.PRIVACY).build();
        StrategyCycle cycle = aStrategyCycle()
                .id(CYCLE_ID)
                .strategyId(STRATEGY_ID)
                .strategyVersionId(VERSION_ID)
                .startAmount(new BigDecimal("6989.00"))
                .startDate(LocalDate.of(2026, 1, 1))
                .createdAt(Instant.now())
                .build();
        CyclePosition latest = aCyclePosition()
                .strategyCycleId(CYCLE_ID)
                .deposit(new BigDecimal("6665.31"))
                .closingPrice(new BigDecimal("266.65"))
                .avgPrice(new BigDecimal("223.41"))
                .holdings(BigDecimal.valueOf(2))
                .createdAt(Instant.now())
                .build();
        when(accountPort.findByIdOrThrow(ACCOUNT_ID)).thenReturn(account);
        when(strategyStore.findByIdOrThrow(STRATEGY_ID)).thenReturn(strategy);
        when(strategyCycleStore.requireLatestByStrategyId(STRATEGY_ID)).thenReturn(cycle);
        lenient().when(cyclePositionStore.findLatestOne(CYCLE_ID)).thenReturn(Optional.of(latest));
        lenient().when(orderStore.findByStrategyId(any(), any(), any())).thenReturn(ordersOnDate);
        lenient().when(orderStore.findCurrentLedgerOrders(any(), any())).thenReturn(ordersOnDate);
        // KST 1/6 거래일 = 미국 1/5 정규장(23:30~06:00 KST) → postClose 06:10 KST
        lenient().when(marketCalendarPort.findSession(TODAY)).thenReturn(Optional.of(new MarketSessionTimes(
                Instant.parse("2026-01-05T14:30:00Z"), Instant.parse("2026-01-05T21:00:00Z"))));
    }

    private static Order orderWithLeg(String leg) {
        Order o = org.mockito.Mockito.mock(Order.class);
        lenient().when(o.orderLeg()).thenReturn(leg);
        lenient().when(o.isStrategyOrder()).thenReturn(!Order.UNKNOWN_LEG.equals(leg)); // mock이라 술어도 leg에 맞춰 stub
        return o;
    }

    @Test
    void correctManualFills_unreportedDayWithStrategyOrderAndNoOrderNo_rejected() {
        stubGuardFixture(List.of(orderWithLeg("LOC_BUY")));
        when(batchRunStore.isReported(TODAY, STRATEGY_ID)).thenReturn(false);

        assertThatThrownBy(() -> service.correctManualFills(guardCommand(TODAY, null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("주문번호");

        verify(cyclePositionStore, never()).save(any());
        verify(orderStore, never()).saveAll(any());
    }

    @Test
    void correctManualFills_nextTradeDateUnreported_rejected() {
        stubGuardFixture(List.of(orderWithLeg("LOC_BUY")));
        when(batchRunStore.isReported(TODAY.plusDays(1), STRATEGY_ID)).thenReturn(false);

        assertThatThrownBy(() -> service.correctManualFills(guardCommand(TODAY.plusDays(1), null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("주문번호");
    }

    @Test
    void correctManualFills_tradeDateBeyondNextTradeDate_rejected() {
        stubGuardFixture(List.of());

        assertThatThrownBy(() -> service.correctManualFills(guardCommand(TODAY.plusDays(2), "EXT-1")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("미래 날짜");

        verify(cyclePositionStore, never()).save(any());
        verify(orderStore, never()).saveAll(any());
    }

    @Test
    void correctManualFills_tradeDateBeforeCycleStart_rejected() {
        stubGuardFixture(List.of()); // 사이클 시작일 2026-01-01

        assertThatThrownBy(() -> service.correctManualFills(guardCommand(LocalDate.of(2025, 12, 31), "EXT-1")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("사이클 시작일");

        verify(orderStore, never()).saveAll(any());
    }

    @Test
    void correctManualFills_endedCycle_rejectedBeforeOtherChecks() {
        StrategyCycle ended = aStrategyCycle()
                .id(CYCLE_ID)
                .strategyId(STRATEGY_ID)
                .strategyVersionId(VERSION_ID)
                .startAmount(new BigDecimal("6989.00"))
                .startDate(LocalDate.of(2025, 12, 21))
                .endDate(LocalDate.of(2026, 1, 2))
                .createdAt(Instant.now())
                .build();
        when(accountPort.findByIdOrThrow(ACCOUNT_ID)).thenReturn(account());
        when(strategyStore.findByIdOrThrow(STRATEGY_ID)).thenReturn(privacy());
        when(strategyCycleStore.requireLatestByStrategyId(STRATEGY_ID)).thenReturn(ended);

        assertThatThrownBy(() -> service.correctManualFills(command(sell(1, "EXT-1"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("종료된 사이클");

        // 종료 사이클이면 중복·리포트 검사와 포지션 조회 전에 끝난다
        verify(orderStore, never()).existsByStrategyCycleIdAndTradeDateAndExternalOrderId(any(), any(), any());
        verify(cyclePositionStore, never()).findLatestOne(any());
    }

    @Test
    void correctManualFills_withExternalOrderNo_passes() {
        stubGuardFixture(List.of(orderWithLeg("LOC_BUY")));

        service.correctManualFills(guardCommand(TODAY, "EXT-1"));

        verify(orderStore).saveAll(any());
    }

    @Test
    void correctManualFills_alreadyReported_passes() {
        stubGuardFixture(List.of(orderWithLeg("LOC_BUY")));
        when(batchRunStore.isReported(TODAY, STRATEGY_ID)).thenReturn(true);

        service.correctManualFills(guardCommand(TODAY, null));

        verify(orderStore).saveAll(any());
    }

    @Test
    void correctManualFills_pastTradeDate_passes() {
        stubGuardFixture(List.of(orderWithLeg("LOC_BUY")));

        service.correctManualFills(guardCommand(TODAY.minusDays(1), null));

        verify(orderStore).saveAll(any());
        verify(batchRunStore, never()).isReported(any(), any());
    }

    @Test
    void correctManualFills_onlyManualCorrectionRowsOnDay_passes() {
        stubGuardFixture(List.of(orderWithLeg(Order.UNKNOWN_LEG)));
        lenient().when(batchRunStore.isReported(TODAY, STRATEGY_ID)).thenReturn(false);

        service.correctManualFills(guardCommand(TODAY, null));

        verify(orderStore).saveAll(any());
    }

    @Test
    void correctManualFills_sellQuantityGreaterThanHoldings_throws() {
        Account account = anAccount()
                .id(ACCOUNT_ID)
                .userId(USER_ID)
                .nickname("TOSS")
                .accountNo("12345678")
                .appKey("app")
                .build();
        Strategy strategy = aStrategy().id(STRATEGY_ID).accountId(ACCOUNT_ID).type(StrategyType.PRIVACY).build();
        StrategyCycle cycle = aStrategyCycle()
                .id(CYCLE_ID)
                .strategyId(STRATEGY_ID)
                .strategyVersionId(VERSION_ID)
                .startAmount(new BigDecimal("6989.00"))
                .startDate(LocalDate.of(2025, 12, 21))
                .createdAt(Instant.now())
                .build();
        CyclePosition latest = aCyclePosition()
                .strategyCycleId(CYCLE_ID)
                .deposit(new BigDecimal("6665.31"))
                .closingPrice(new BigDecimal("266.65"))
                .avgPrice(new BigDecimal("223.41"))
                .holdings(BigDecimal.valueOf(2))
                .createdAt(Instant.now())
                .build();
        ManualTradeCorrectionCommand command = new ManualTradeCorrectionCommand(
                USER_ID, ACCOUNT_ID, STRATEGY_ID,
                List.of(new ManualTradeCorrectionCommand.Fill(
                        LocalDate.of(2026, 1, 5), OrderDirection.SELL, BigDecimal.valueOf(3),
                        new BigDecimal("267.37"), null, null)));

        when(accountPort.findByIdOrThrow(ACCOUNT_ID)).thenReturn(account);
        when(strategyStore.findByIdOrThrow(STRATEGY_ID)).thenReturn(strategy);
        when(strategyCycleStore.requireLatestByStrategyId(STRATEGY_ID)).thenReturn(cycle);
        when(cyclePositionStore.findLatestOne(CYCLE_ID)).thenReturn(Optional.of(latest));

        assertThatThrownBy(() -> service.correctManualFills(command))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("매도 수량");

        verify(orderStore, never()).saveAll(any());
        verify(cyclePositionStore, never()).save(any());
        // 청산 미발생 — 사이클 종료 이벤트 미발행
        verify(eventPublisher, never()).publishEvent(any(CycleCompletedEvent.class));
    }

    @Test
    void correctManualFills_vrLiquidation_keepsCycleOpenAndActive() {
        // VR은 청산에도 사이클 유지 — 닫으면 재개가 재오픈하지 않아 좀비 사이클로 영구 정지된다
        Strategy vr = aStrategy()
                .id(STRATEGY_ID)
                .accountId(ACCOUNT_ID)
                .type(StrategyType.VR)
                .ticker(StrategyTicker.TQQQ)
                .build();
        stubSelection(vr);

        ManualTradeCorrectionResult result = service.correctManualFills(command(sell(2, "VR-1")));

        assertThat(result.finalHoldings()).isZero();
        assertThat(result.cycleEnded()).isFalse();
        assertThat(result.strategyStatus()).isEqualTo(StrategyStatus.ACTIVE);
        verify(strategyCycleStore, never()).markEnded(any(), any(), any());
        verify(strategyStore, never()).save(any());
        verify(cyclePositionStore).save(any());
        verify(orderStore).saveAll(any());
    }

    @Test
    void DCA_보정은_원장에_반영되고_사이클은_유지() {
        // DCA는 영구 사이클 — 청산해도 사이클 유지, 원장 예수금은 기존 6665.31에 매도 대금 2 × 267.37이 더해진다
        Strategy dca = aStrategy()
                .id(STRATEGY_ID)
                .accountId(ACCOUNT_ID)
                .type(StrategyType.DCA)
                .ticker(StrategyTicker.UPRO)
                .build();
        stubSelection(dca);

        ManualTradeCorrectionResult result = service.correctManualFills(command(sell(2, "DCA-1")));

        assertThat(result.finalHoldings()).isZero();
        assertThat(result.cycleEnded()).isFalse();
        assertThat(result.finalDeposit()).isEqualByComparingTo("7200.05");
        verify(strategyCycleStore, never()).markEnded(any(), any(), any());
        ArgumentCaptor<CyclePosition> captor = ArgumentCaptor.forClass(CyclePosition.class);
        verify(cyclePositionStore).save(captor.capture());
        assertThat(captor.getValue().deposit()).isEqualByComparingTo("7200.05");
        verify(orderStore).saveAll(any());
    }

    @Test
    void 주식_소수_보정은_400() {
        stubSelection(privacy());
        ManualTradeCorrectionCommand.Fill buy = new ManualTradeCorrectionCommand.Fill(LocalDate.of(2026, 1, 5),
                OrderDirection.BUY, new BigDecimal("1.5"), new BigDecimal("267.37"), "S-1", null);

        assertThatThrownBy(() -> service.correctManualFills(command(buy)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("정수");
        verify(cyclePositionStore, never()).save(any());
        verify(orderStore, never()).saveAll(any());
    }

    @Test
    void correctManualFills_alreadyAppliedExternalOrderId_rejected() {
        // 타임아웃 후 재요청 — 같은 증권사 주문번호가 이미 반영돼 있으면 이중 반영하지 않는다
        stubSelection(privacy());
        when(orderStore.existsByStrategyCycleIdAndTradeDateAndExternalOrderId(CYCLE_ID, LocalDate.of(2026, 1, 5), "DUP-1")).thenReturn(true);

        assertThatThrownBy(() -> service.correctManualFills(command(sell(1, "DUP-1"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("이미 반영된");
        verify(cyclePositionStore, never()).save(any());
        verify(orderStore, never()).saveAll(any());
    }

    @Test
    void correctManualFills_duplicateExternalOrderIdInSameRequest_rejected() {
        stubSelection(privacy());

        assertThatThrownBy(() -> service.correctManualFills(command(sell(1, "SAME"), sell(1, "SAME"))))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("중복된");
        verify(cyclePositionStore, never()).save(any());
    }

    @Test
    void correctManualFills_sameExternalOrderIdOnDifferentTradeDates_allowedUnderCycleLock() {
        // 증권사 주문번호는 일자별 채번 — 다른 거래일의 같은 번호는 별개 체결, 판정 전 사이클 행을 잠근다
        stubSelection(privacy());
        ManualTradeCorrectionCommand.Fill day1 = sell(1, "ODNO-1");
        ManualTradeCorrectionCommand.Fill day2 = new ManualTradeCorrectionCommand.Fill(LocalDate.of(2026, 1, 6),
                OrderDirection.SELL, BigDecimal.ONE, new BigDecimal("267.37"), "ODNO-1", null);

        ManualTradeCorrectionResult result = service.correctManualFills(command(day1, day2));

        assertThat(result.processedCount()).isEqualTo(2);
        verify(strategyCycleStore).lockForUpdate(CYCLE_ID);
    }

    @Test
    void correctManualFills_cycleEndedWhileWaitingForLock_rejected() {
        stubSelection(privacy());
        StrategyCycle open = strategyCycleStore.requireLatestByStrategyId(STRATEGY_ID);
        StrategyCycle ended = aStrategyCycle().id(CYCLE_ID).strategyId(STRATEGY_ID).strategyVersionId(VERSION_ID)
                .startAmount(open.startAmount()).startDate(open.startDate()).endDate(LocalDate.of(2026, 1, 2)).build();
        when(strategyCycleStore.requireLatestByStrategyId(STRATEGY_ID)).thenReturn(open, ended);

        assertThatThrownBy(() -> service.correctManualFills(command(sell(1, "EXT-1"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("종료된 사이클");
        verify(cyclePositionStore, never()).save(any());
    }

    @Test
    void correctManualFills_newCycleOpenedWhileWaitingForLock_rejected() {
        stubSelection(privacy());
        StrategyCycle open = strategyCycleStore.requireLatestByStrategyId(STRATEGY_ID);
        StrategyCycle next = aStrategyCycle().id(UUID.randomUUID()).strategyId(STRATEGY_ID).strategyVersionId(VERSION_ID)
                .startAmount(open.startAmount()).startDate(open.startDate()).build();
        when(strategyCycleStore.requireLatestByStrategyId(STRATEGY_ID)).thenReturn(open, next);

        assertThatThrownBy(() -> service.correctManualFills(command(sell(1, "EXT-1"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("사이클이 바뀌어");
        verify(cyclePositionStore, never()).save(any());
    }

    private Account account() {
        return anAccount().id(ACCOUNT_ID).userId(USER_ID).nickname("TOSS").accountNo("12345678").appKey("app").build();
    }

    private Strategy privacy() {
        return aStrategy().id(STRATEGY_ID).accountId(ACCOUNT_ID).type(StrategyType.PRIVACY).build();
    }

    // 보유 2주 사이클까지 선택 체인 stub — 중복 검사에서 거절되는 경로는 포지션 조회 전에 끝나므로 lenient
    private void stubSelection(Strategy strategy) {
        StrategyCycle cycle = aStrategyCycle()
                .id(CYCLE_ID)
                .strategyId(STRATEGY_ID)
                .strategyVersionId(VERSION_ID)
                .startAmount(new BigDecimal("6989.00"))
                .startDate(LocalDate.of(2025, 12, 21))
                .createdAt(Instant.now())
                .build();
        CyclePosition latest = aCyclePosition()
                .strategyCycleId(CYCLE_ID)
                .deposit(new BigDecimal("6665.31"))
                .closingPrice(new BigDecimal("266.65"))
                .avgPrice(new BigDecimal("223.41"))
                .holdings(BigDecimal.valueOf(2))
                .createdAt(Instant.now())
                .build();
        when(accountPort.findByIdOrThrow(ACCOUNT_ID)).thenReturn(account());
        when(strategyStore.findByIdOrThrow(STRATEGY_ID)).thenReturn(strategy);
        when(strategyCycleStore.requireLatestByStrategyId(STRATEGY_ID)).thenReturn(cycle);
        lenient().when(cyclePositionStore.findLatestOne(CYCLE_ID)).thenReturn(Optional.of(latest));
    }

    private static ManualTradeCorrectionCommand.Fill sell(int quantity, String externalOrderId) {
        return new ManualTradeCorrectionCommand.Fill(LocalDate.of(2026, 1, 5), OrderDirection.SELL, BigDecimal.valueOf(quantity),
                new BigDecimal("267.37"), externalOrderId, null);
    }

    private static ManualTradeCorrectionCommand command(ManualTradeCorrectionCommand.Fill... fills) {
        return new ManualTradeCorrectionCommand(USER_ID, ACCOUNT_ID, STRATEGY_ID, List.of(fills));
    }

    @Test
    void correctManualFills_rejects_archived_strategy() {
        when(accountPort.findByIdOrThrow(ACCOUNT_ID)).thenReturn(account());
        when(strategyStore.findByIdOrThrow(STRATEGY_ID)).thenReturn(aStrategy()
                .id(STRATEGY_ID)
                .accountId(ACCOUNT_ID)
                .type(StrategyType.PRIVACY)
                .status(StrategyStatus.ARCHIVED)
                .build());

        assertThatThrownBy(() -> service.correctManualFills(command(sell(1, "X-1"))))
                .isInstanceOf(IllegalStateException.class).hasMessage("종료된 전략은 변경할 수 없습니다.");

        verify(strategyCycleStore, never()).lockForUpdate(any());
    }

    // ===== 마감 리포트 창 가드 — FIXED(12:00 KST)는 postClose 이후 =====
    private static final String WINDOW_MSG = "마감 리포트가 끝나기 전에는 수동 체결 보정을 할 수 없습니다.";

    @Test
    void reportWindow_afterPostCloseUnreportedWithStrategyOrder_rejected() {
        stubWindowFixture(List.of(orderWithLeg("LOC_BUY")), Broker.TOSS);
        when(batchRunStore.isReported(TODAY, STRATEGY_ID)).thenReturn(false);

        assertThatThrownBy(() -> service.correctManualFills(guardCommand(TODAY.minusDays(1), "EXT-1")))
                .isInstanceOf(IllegalStateException.class).hasMessage(WINDOW_MSG);

        verify(cyclePositionStore, never()).save(any());
        verify(orderStore, never()).saveAll(any());
    }

    @Test
    void reportWindow_alreadyReported_passes() {
        stubWindowFixture(List.of(orderWithLeg("LOC_BUY")), Broker.TOSS);
        when(batchRunStore.isReported(TODAY, STRATEGY_ID)).thenReturn(true);

        service.correctManualFills(guardCommand(TODAY.minusDays(1), "EXT-1"));

        verify(orderStore).saveAll(any());
    }

    @Test
    void reportWindow_onlyUnknownLegOrdersToday_passes() {
        stubWindowFixture(List.of(orderWithLeg(Order.UNKNOWN_LEG)), Broker.TOSS);

        service.correctManualFills(guardCommand(TODAY.minusDays(1), "EXT-1"));

        verify(orderStore).saveAll(any());
    }

    private static Order orderWithLegAndExternalId(String leg, String externalOrderId) {
        Order o = orderWithLeg(leg);
        lenient().when(o.externalOrderId()).thenReturn(externalOrderId);
        return o;
    }

    private void stubPaused() {
        when(strategyStore.findByIdOrThrow(STRATEGY_ID)).thenReturn(aStrategy()
                .id(STRATEGY_ID)
                .accountId(ACCOUNT_ID)
                .type(StrategyType.PRIVACY)
                .status(StrategyStatus.PAUSED)
                .build());
    }

    @Test
    void reportWindow_pausedWithOnlyUnplacedOrders_passes() {
        stubWindowFixture(List.of(orderWithLegAndExternalId("LOC_BUY", null)), Broker.TOSS);
        stubPaused();

        service.correctManualFills(guardCommand(TODAY.minusDays(1), "EXT-1"));

        verify(orderStore).saveAll(any());
    }

    @Test
    void reportWindow_pausedWithPlacedOrder_rejected() {
        stubWindowFixture(List.of(orderWithLegAndExternalId("LOC_BUY", "EXT-0")), Broker.TOSS);
        stubPaused();

        assertThatThrownBy(() -> service.correctManualFills(guardCommand(TODAY.minusDays(1), "EXT-1")))
                .isInstanceOf(IllegalStateException.class).hasMessage(WINDOW_MSG);
    }

    @Test
    void reportWindow_beforePostClose_passes() {
        stubGuardFixture(List.of(orderWithLeg("LOC_BUY"))); // 04:00 KST

        service.correctManualFills(guardCommand(TODAY.minusDays(1), "EXT-1"));

        verify(orderStore).saveAll(any());
        verify(batchRunStore, never()).isReported(any(), any());
    }

    // ===== 원장에 반영되지 않은 주문이 있을 때 사이클 종료 거절 =====

    private void stubOrder(LocalDate tradeDate, OrderStatus status, String externalOrderId, BigDecimal filledQuantity) {
        stubOrder(CYCLE_ID, tradeDate, status, externalOrderId, filledQuantity);
    }

    private void stubOrder(UUID cycleId, LocalDate tradeDate, OrderStatus status, String externalOrderId, BigDecimal filledQuantity) {
        Order order = anOrder().accountId(ACCOUNT_ID).strategyCycleId(cycleId).tradeDate(tradeDate).orderLeg("PRIVACY_BUY_01")
                .status(status).externalOrderId(externalOrderId).filledQuantity(filledQuantity).build();
        lenient().when(orderStore.findByStrategyId(STRATEGY_ID, tradeDate, tradeDate)).thenReturn(List.of(order));
    }

    private void assertClosingRejected() {
        assertThatThrownBy(() -> service.correctManualFills(command(sell(2, "EXT-1"))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("원장에 반영되지 않은 주문");
        verify(strategyCycleStore, never()).markEnded(any(), any(), any());
        verify(orderStore, never()).saveAll(any());
        verify(eventPublisher, never()).publishEvent(any(CycleCompletedEvent.class));
    }

    @ParameterizedTest
    @EnumSource(value = OrderStatus.class, names = {"PLANNED", "SUBMITTING", "PLACED"})
    void correctManualFills_liquidationWithLiveOrder_rejected(OrderStatus status) {
        stubSelection(privacy());
        stubOrder(TODAY.plusDays(1), status, null, null); // 다음 거래일 몫도 본다

        assertClosingRejected();
    }

    @Test
    void correctManualFills_liquidationWithCancelledPartialFill_rejected() {
        stubSelection(privacy());
        stubOrder(TODAY.plusDays(1), OrderStatus.CANCELLED, "ORD-1", BigDecimal.ONE);

        assertClosingRejected();
    }

    @Test
    void correctManualFills_liquidationWithCancelledUnknownFill_rejected() {
        stubSelection(privacy());
        stubOrder(TODAY.plusDays(1), OrderStatus.CANCELLED, "ORD-1", null); // 취소 뒤 체결 조회 실패

        assertClosingRejected();
    }

    @Test
    void correctManualFills_liquidationWithCancelledZeroFill_passes() {
        stubSelection(privacy());
        stubOrder(TODAY.plusDays(1), OrderStatus.CANCELLED, "ORD-1", BigDecimal.ZERO);

        assertThat(service.correctManualFills(command(sell(2, "EXT-1"))).finalHoldings()).isZero();
    }

    @Test
    void correctManualFills_liquidationAfterReport_ignoresCorrectedOrder() {
        stubSelection(privacy());
        lenient().when(batchRunStore.isReported(TODAY, STRATEGY_ID)).thenReturn(true);
        stubOrder(TODAY, OrderStatus.PLACED, "ORD-1", null); // 리포트 뒤 접수 결과를 PLACED로 정정한 주문

        assertThat(service.correctManualFills(command(sell(2, "EXT-1"))).finalHoldings()).isZero();
    }

    @Test
    void correctManualFills_liquidation_ignoresPreviousCycleOrder() {
        stubSelection(privacy());
        stubOrder(UUID.randomUUID(), TODAY.plusDays(1), OrderStatus.PLACED, "ORD-1", null);

        assertThat(service.correctManualFills(command(sell(2, "EXT-1"))).finalHoldings()).isZero();
    }

    @Test
    void correctManualFills_partialSellWithLiveOrder_passes() {
        stubSelection(privacy());
        stubOrder(TODAY.plusDays(1), OrderStatus.PLACED, "ORD-1", null);

        service.correctManualFills(command(sell(1, "EXT-1"))); // 사이클이 이어지면 리포트가 집계한다

        verify(orderStore).saveAll(any());
    }

    // ===== 주식분할 =====

    @Test
    void 분할_기준이_다른_거래일이면_잠금_뒤에_거절하고_원장을_바꾸지_않는다() {
        stubGuardFixture(List.of());
        LocalDate yesterday = TODAY.minusDays(1);
        ManualTradeCorrectionCommand command = new ManualTradeCorrectionCommand(USER_ID, ACCOUNT_ID, STRATEGY_ID,
                List.of(guardCommand(yesterday, "A").fills().getFirst(), guardCommand(TODAY, "B").fills().getFirst()));
        org.mockito.Mockito.doThrow(new IllegalStateException("분할 거절")).when(splitGuard).requireSameSplitBasis(any(), any());

        assertThatThrownBy(() -> service.correctManualFills(command)).isInstanceOf(IllegalStateException.class).hasMessage("분할 거절");

        var order = org.mockito.Mockito.inOrder(strategyCycleStore, splitGuard);
        order.verify(strategyCycleStore).lockForUpdate(CYCLE_ID);
        order.verify(splitGuard).requireSameSplitBasis(any(), org.mockito.ArgumentMatchers.eq(List.of(yesterday, TODAY)));
        verify(cyclePositionStore, never()).save(any());
        verify(orderStore, never()).saveAll(any());
    }
}
