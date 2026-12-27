package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.domain.model.CycleRestartPolicy;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.support.FixedClockTestConfig;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.account.domain.model.Account;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.domain.model.MarketSessionTimes;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.support.TradingFixtures;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.broker.application.port.output.BrokerPricePort;
import com.kista.tradingcore.matching.domain.model.StrategyVrDetail;
import com.kista.tradingcore.trading.domain.model.CyclePositionInfiniteDetail;
import com.kista.tradingcore.trading.domain.model.FieldRejectedException;
import com.kista.tradingcore.trading.domain.model.StrategyCycleVrDetail;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.adapter.out.persistence.TradingBatchRunStore;
import com.kista.tradingcore.trading.domain.model.CycleCapitalEvent;
import com.kista.tradingcore.trading.domain.model.InjectCapitalCommand;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.WithdrawCapitalCommand;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.context.ApplicationEventPublisher;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.matching.domain.strategy.InfiniteCycleOrderStrategy;
import com.kista.tradingcore.trading.domain.model.StrategyInfiniteDetail;
import com.kista.tradingcore.trading.application.event.StrategyCapitalChangedEvent;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.Mockito.mock;
import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static com.kista.tradingcore.support.TradingFixtures.anOrder;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("CapitalLedgerService 단위 테스트 (추가·인출)")
class CapitalLedgerServiceTest {

    @Mock StrategyStore strategyStore;
    @Mock AccountPort accountPort;
    @Mock StrategyCycleStore strategyCycleStore;
    @Mock CyclePositionStore cyclePositionStore;
    @Mock OrderStore orderStore;
    @Mock ApplicationEventPublisher eventPublisher;
    @Mock TradingBatchRunStore batchRunStore;
    @Mock CycleOrderStrategies cycleOrderStrategies;
    @Mock MarketCalendarPort marketCalendarPort;
    @Mock SplitGuard splitGuard;
    @Mock MarketDataClient marketData;
    @Mock BrokerPricePort brokerPricePort;
    @Mock FullWithdrawalCycleRestarter cycleRestarter;
    final CycleOrderStrategies minSeedStrategies = new CycleOrderStrategies(List.of(new InfiniteCycleOrderStrategy(null, null)));

    CapitalLedgerService service;
    CapitalAdjustmentService withdrawal; // 인출 진입점(전일종가 선조회 후 service.withdraw 호출)

    private final UUID strategyId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID accountId = UUID.randomUUID();
    private final UUID cycleId = UUID.randomUUID();
    private final UUID latestId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        service = newService(FixedClockTestConfig.FIXED);
        withdrawal = new CapitalAdjustmentService(strategyStore, accountPort,
                new InfiniteMinSeedGuard(marketData, minSeedStrategies, strategyStore), service, brokerPricePort, new AccountBudgetLock(),
                cycleRestarter, mock(FullWithdrawalFillRefresher.class));
        stubAccount(TradingFixtures.stockAccount(accountId, userId)); // 기본: 주식(USD) 계좌
    }

    // 소유권 검증 default 메서드 자체를 stub — 반환 계좌의 통화·시장이 금액 자릿수·리포트 창 검사를 정한다
    private void stubAccount(Account account) {
        org.mockito.Mockito.lenient().when(accountPort.requireOwnedAccount(accountId, userId)).thenReturn(account);
    }

    private CapitalLedgerService newService(Clock clock) {
        return new CapitalLedgerService(strategyStore, accountPort, strategyCycleStore, cyclePositionStore, orderStore, batchRunStore,
                new StrategyLedgerBudget(cyclePositionStore, orderStore, batchRunStore, cycleOrderStrategies), marketCalendarPort, splitGuard, clock, eventPublisher,
                TestCycleOrderComputers.kinds(cyclePositionStore, strategyStore,
                        strategyCycleStore, orderStore, marketData, marketCalendarPort));
    }

    private void stub(StrategyType type, BigDecimal holdings, BigDecimal avg, LocalDate endDate) {
        when(strategyStore.findByIdOrThrow(strategyId)).thenReturn(
                aStrategy().id(strategyId).accountId(accountId).type(type).build());
        lenient(strategyCycleStore.requireLatestByStrategyId(strategyId)).thenReturn(aStrategyCycle()
                .id(cycleId)
                .strategyId(strategyId)
                .strategyVersionId(UUID.randomUUID())
                .startAmount(new BigDecimal("1000.00"))
                .startDate(LocalDate.of(2026, 1, 1))
                .endDate(endDate)
                .build());
        lenient(cyclePositionStore.findLatestOne(cycleId)).thenReturn(Optional.of(aCyclePosition()
                .id(latestId)
                .strategyCycleId(cycleId)
                .deposit(new BigDecimal("500.00"))
                .closingPrice(new BigDecimal("30.00"))
                .avgPrice(avg)
                .holdings(holdings)
                .build()));
    }

    private static <T> org.mockito.stubbing.OngoingStubbing<T> lenient(T call) {
        return org.mockito.Mockito.lenient().when(call);
    }

    private AccountBalance updatedBalance() {
        ArgumentCaptor<AccountBalance> c = ArgumentCaptor.forClass(AccountBalance.class);
        verify(cyclePositionStore).updateBalance(eq(latestId), c.capture());
        verify(cyclePositionStore, never()).save(any()); // append 금지 — 최신 행만 갱신
        return c.getValue();
    }

    @Test
    void depositOnly_addsDepositAndStartAmount_keepsHoldingsAndAvg() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), null);

        service.inject(strategyId, userId, new InjectCapitalCommand(new BigDecimal("300.00"), null, null), null);

        AccountBalance p = updatedBalance();
        assertThat(p.deposit()).isEqualByComparingTo("800.00");
        assertThat(p.holdings()).isEqualByComparingTo("10");
        assertThat(p.avgPrice()).isEqualByComparingTo("20.0000");
        verify(strategyCycleStore).updateStartAmount(cycleId, new BigDecimal("1300.00"));
        verify(eventPublisher).publishEvent(new StrategyCapitalChangedEvent(userId));
    }

    private CycleCapitalEvent savedEvent() {
        ArgumentCaptor<CycleCapitalEvent> c = ArgumentCaptor.forClass(CycleCapitalEvent.class);
        verify(strategyCycleStore).saveCapitalEvent(c.capture());
        return c.getValue();
    }

    private void assertEvent(CycleCapitalEvent e, CycleCapitalEvent.Kind kind, String deposit, String holdings, String principal) {
        assertThat(e.id()).isNull();
        assertThat(e.strategyCycleId()).isEqualTo(cycleId);
        assertThat(e.cyclePositionId()).isEqualTo(latestId);
        assertThat(e.kind()).isEqualTo(kind);
        assertThat(e.depositDelta()).isEqualByComparingTo(deposit);
        assertThat(e.holdingsDelta()).isEqualByComparingTo(holdings);
        assertThat(e.principalDelta()).isEqualByComparingTo(principal);
        assertThat(e.occurredAt()).isEqualTo(Instant.now(FixedClockTestConfig.FIXED));
    }

    @Test
    void inject_rejects_archived_strategy() {
        when(strategyStore.findByIdOrThrow(strategyId)).thenReturn(
                aStrategy()
                        .id(strategyId)
                        .accountId(accountId)
                        .type(StrategyType.PRIVACY)
                        .status(StrategyStatus.ARCHIVED)
                        .build());

        assertThatThrownBy(() -> service.inject(strategyId, userId, new InjectCapitalCommand(new BigDecimal("500.00"), null, null), null))
                .isInstanceOf(IllegalStateException.class).hasMessage("종료된 전략은 변경할 수 없습니다.");

        verify(strategyCycleStore, never()).lockForUpdate(any());
        verify(cyclePositionStore, never()).updateBalance(any(), any());
    }

    @Test
    void inject_depositAndShares_recordsEvent() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("100.0000"), null);

        service.inject(strategyId, userId, new InjectCapitalCommand(new BigDecimal("500.00"), 5, new BigDecimal("120.00")), null);

        assertEvent(savedEvent(), CycleCapitalEvent.Kind.INJECT, "500", "5", "1100"); // 500 + 5×120
    }

    @Test
    void inject_depositOnly_recordsZeroHoldingsDelta() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("100.0000"), null);

        service.inject(strategyId, userId, new InjectCapitalCommand(new BigDecimal("300.00"), null, null), null);

        assertEvent(savedEvent(), CycleCapitalEvent.Kind.INJECT, "300", "0", "300");
    }

    @Test
    void withdraw_recordsNegativeDeltas() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("100.0000"), null);

        withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(new BigDecimal("300.00"), null));

        assertEvent(savedEvent(), CycleCapitalEvent.Kind.WITHDRAW, "-300", "0", "-300");
    }

    @Test
    void sharesOnly_weightedAverage() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), null);

        service.inject(strategyId, userId, new InjectCapitalCommand(null, 10, new BigDecimal("30.00")), null);

        AccountBalance p = updatedBalance();
        assertThat(p.holdings()).isEqualByComparingTo("20");
        assertThat(p.avgPrice()).isEqualByComparingTo("25.0000"); // (20×10 + 30×10) / 20
        assertThat(p.deposit()).isEqualByComparingTo("500.00");
        verify(strategyCycleStore).updateStartAmount(cycleId, new BigDecimal("1300.00"));
    }

    @Test
    void sharesOnly_avgRoundsDirectlyToScale2() {
        stub(StrategyType.PRIVACY, BigDecimal.valueOf(199), new BigDecimal("45.12"), null);

        service.inject(strategyId, userId, new InjectCapitalCommand(null, 1, new BigDecimal("46.11")), null);

        // (199×45.12 + 46.11) / 200 = 45.12495 → 4자리 선반올림 45.1250 경유 금지
        assertThat(updatedBalance().avgPrice()).isEqualTo(new BigDecimal("45.12"));
    }

    @Test
    void sharesFromZeroHoldings_avgEqualsSharePrice() {
        stub(StrategyType.PRIVACY, BigDecimal.ZERO, null, null);

        service.inject(strategyId, userId, new InjectCapitalCommand(null, 4, new BigDecimal("12.5000")), null);

        AccountBalance p = updatedBalance();
        assertThat(p.holdings()).isEqualByComparingTo("4");
        assertThat(p.avgPrice()).isEqualByComparingTo("12.5000");
    }

    @Test
    void depositAndShares_bothApplied_startAmountIncludesBoth() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), null);

        service.inject(strategyId, userId, new InjectCapitalCommand(new BigDecimal("100.00"), 5, new BigDecimal("40.00")), null);

        AccountBalance p = updatedBalance();
        assertThat(p.deposit()).isEqualByComparingTo("600.00");
        assertThat(p.holdings()).isEqualByComparingTo("15");
        assertThat(p.avgPrice()).isEqualByComparingTo("26.67"); // (200 + 200) / 15 = 26.666… → scale 2 HALF_UP
        verify(strategyCycleStore).updateStartAmount(cycleId, new BigDecimal("1300.00")); // 1000 + 100 + 5×40
    }

    @Test
    void infinite_updatesInPlace_noAppendNoDetailCopy() {
        stub(StrategyType.INFINITE, BigDecimal.TEN, new BigDecimal("20.0000"), null);

        service.inject(strategyId, userId, new InjectCapitalCommand(new BigDecimal("100.00"), null, null), null);

        updatedBalance();
        verify(cyclePositionStore, never()).save(any());
    }

    @Test
    void usesFreshCycleStartAmountAfterLock() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        StrategyCycle stale = strategyCycleStore.requireLatestByStrategyId(strategyId);
        StrategyCycle fresh = aStrategyCycle()
                .id(cycleId)
                .strategyId(strategyId)
                .strategyVersionId(stale.strategyVersionId())
                .startAmount(new BigDecimal("1500.00"))
                .startDate(stale.startDate())
                .build();
        when(strategyCycleStore.requireLatestByStrategyId(strategyId)).thenReturn(stale, fresh);

        service.inject(strategyId, userId, new InjectCapitalCommand(new BigDecimal("100.00"), null, null), null);

        verify(strategyCycleStore).updateStartAmount(cycleId, new BigDecimal("1600.00"));
    }

    @Test
    void rejects_cycleEndedWhileWaitingForLock() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        StrategyCycle open = strategyCycleStore.requireLatestByStrategyId(strategyId);
        StrategyCycle ended = aStrategyCycle()
                .id(cycleId)
                .strategyId(strategyId)
                .strategyVersionId(open.strategyVersionId())
                .startAmount(open.startAmount())
                .startDate(open.startDate())
                .endDate(LocalDate.of(2026, 2, 1))
                .build();
        when(strategyCycleStore.requireLatestByStrategyId(strategyId)).thenReturn(open, ended);

        assertThatThrownBy(() -> service.inject(strategyId, userId, new InjectCapitalCommand(BigDecimal.ONE, null, null), null))
                .isInstanceOf(IllegalStateException.class).hasMessage("진행 중인 사이클이 없어 투자금을 추가할 수 없습니다.");
        verify(cyclePositionStore, never()).updateBalance(any(), any());
        verify(strategyCycleStore, never()).updateStartAmount(any(), any());
    }

    @Test
    @DisplayName("잠금을 기다리는 동안 롤오버가 새 사이클을 열었으면 새 사이클을 잠가 그 위에서 추가한다")
    void inject_rolloverOpenedNewCycleWhileWaiting_appliesToNewCycle() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        StrategyCycle old = strategyCycleStore.requireLatestByStrategyId(strategyId);
        UUID newCycleId = UUID.randomUUID();
        UUID newLatestId = UUID.randomUUID();
        StrategyCycle rolled = aStrategyCycle()
                .id(newCycleId)
                .strategyId(strategyId)
                .strategyVersionId(old.strategyVersionId())
                .startAmount(new BigDecimal("1200.00"))
                .startDate(LocalDate.of(2026, 2, 1))
                .build();
        when(strategyCycleStore.requireLatestByStrategyId(strategyId)).thenReturn(old, rolled, rolled);
        when(cyclePositionStore.findLatestOne(newCycleId)).thenReturn(Optional.of(aCyclePosition()
                .id(newLatestId).strategyCycleId(newCycleId)
                .deposit(new BigDecimal("700.00")).holdings(BigDecimal.TEN).avgPrice(new BigDecimal("20.0000"))
                .closingPrice(new BigDecimal("30.00")).build()));

        service.inject(strategyId, userId, new InjectCapitalCommand(new BigDecimal("100.00"), null, null), null);

        InOrder order = inOrder(strategyCycleStore);
        order.verify(strategyCycleStore).lockForUpdate(cycleId);
        order.verify(strategyCycleStore).lockForUpdate(newCycleId);
        verify(cyclePositionStore).updateBalance(eq(newLatestId), any());
        verify(cyclePositionStore, never()).updateBalance(eq(latestId), any());
        verify(strategyCycleStore).updateStartAmount(newCycleId, new BigDecimal("1300.00"));
    }

    @Test
    @DisplayName("잠금을 기다리는 동안 롤오버가 새 사이클을 열었으면 인출도 새 사이클 장부로 검증·처리한다")
    void withdraw_rolloverOpenedNewCycleWhileWaiting_appliesToNewCycle() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        StrategyCycle old = strategyCycleStore.requireLatestByStrategyId(strategyId);
        UUID newCycleId = UUID.randomUUID();
        UUID newLatestId = UUID.randomUUID();
        StrategyCycle rolled = aStrategyCycle()
                .id(newCycleId)
                .strategyId(strategyId)
                .strategyVersionId(old.strategyVersionId())
                .startAmount(new BigDecimal("1200.00"))
                .startDate(LocalDate.of(2026, 2, 1))
                .build();
        when(strategyCycleStore.requireLatestByStrategyId(strategyId)).thenReturn(old, rolled, rolled);
        when(cyclePositionStore.findLatestOne(newCycleId)).thenReturn(Optional.of(aCyclePosition()
                .id(newLatestId).strategyCycleId(newCycleId)
                .deposit(new BigDecimal("700.00")).holdings(BigDecimal.TEN).avgPrice(new BigDecimal("20.0000"))
                .closingPrice(new BigDecimal("30.00")).build()));

        // 옛 장부 예수금은 500이라 600은 거절됐을 금액 — 새 사이클 장부(700)로 검증한다
        withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(new BigDecimal("600.00"), null));

        verify(cyclePositionStore).updateBalance(eq(newLatestId), any());
        verify(strategyCycleStore).updateStartAmount(newCycleId, new BigDecimal("600.00"));
    }

    @Test
    @DisplayName("잠금 뒤에도 사이클이 또 바뀌면 다시 시도하라고 거절한다")
    void inject_cycleChangedTwice_rejectsWithRetryMessage() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        StrategyCycle old = strategyCycleStore.requireLatestByStrategyId(strategyId);
        StrategyCycle second = aStrategyCycle().id(UUID.randomUUID()).strategyId(strategyId)
                .strategyVersionId(old.strategyVersionId()).startAmount(old.startAmount()).startDate(LocalDate.of(2026, 2, 1)).build();
        StrategyCycle third = aStrategyCycle().id(UUID.randomUUID()).strategyId(strategyId)
                .strategyVersionId(old.strategyVersionId()).startAmount(old.startAmount()).startDate(LocalDate.of(2026, 3, 1)).build();
        when(strategyCycleStore.requireLatestByStrategyId(strategyId)).thenReturn(old, second, third);

        assertThatThrownBy(() -> service.inject(strategyId, userId, new InjectCapitalCommand(BigDecimal.ONE, null, null), null))
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("진행 중인 사이클이 방금 바뀌어 처리하지 못했습니다. 다시 시도하면 됩니다.");
        verify(cyclePositionStore, never()).updateBalance(any(), any());
        verify(strategyCycleStore, never()).updateStartAmount(any(), any());
    }

    @Test
    void locksCycleBeforeSaving() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), null);

        service.inject(strategyId, userId, new InjectCapitalCommand(new BigDecimal("100.00"), null, null), null);

        InOrder order = inOrder(strategyCycleStore, cyclePositionStore);
        order.verify(strategyCycleStore).lockForUpdate(cycleId);
        order.verify(cyclePositionStore).updateBalance(eq(latestId), any());
    }

    @Test
    void rejects_nothingGiven() {
        when(strategyStore.findByIdOrThrow(strategyId)).thenReturn(
                aStrategy().id(strategyId).accountId(accountId).type(StrategyType.PRIVACY).build());
        assertThatThrownBy(() -> service.inject(strategyId, userId, new InjectCapitalCommand(null, null, null), null))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("추가할 예수금 또는 주식을 입력해야 합니다.");
    }

    @Test
    void rejects_sharesWithoutPrice_andPriceWithoutShares() {
        when(strategyStore.findByIdOrThrow(strategyId)).thenReturn(
                aStrategy().id(strategyId).accountId(accountId).type(StrategyType.PRIVACY).build());
        // 장부 본문은 단가가 채워진 명령만 받는다 — 단가 대입(현재가)·필수 판정은 CapitalAdjustmentService
        assertThatThrownBy(() -> service.inject(strategyId, userId, new InjectCapitalCommand(null, 3, null), null))
                .isInstanceOf(FieldRejectedException.class).hasMessage("주식을 추가하려면 매수단가가 필요합니다.");
        assertThatThrownBy(() -> service.inject(strategyId, userId, new InjectCapitalCommand(BigDecimal.ONE, null, BigDecimal.ONE), null))
                .isInstanceOf(FieldRejectedException.class).hasMessage("매수단가를 입력했다면 추가할 주식 수도 입력해야 합니다.");
    }

    @Test
    void rejects_nonPositiveValues() {
        when(strategyStore.findByIdOrThrow(strategyId)).thenReturn(
                aStrategy().id(strategyId).accountId(accountId).type(StrategyType.PRIVACY).build());
        assertThatThrownBy(() -> service.inject(strategyId, userId, new InjectCapitalCommand(new BigDecimal("-1"), null, null), null))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("추가 금액과 수량은 0보다 커야 합니다.");
        assertThatThrownBy(() -> service.inject(strategyId, userId, new InjectCapitalCommand(null, 0, BigDecimal.ONE), null))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("추가 금액과 수량은 0보다 커야 합니다.");
    }

    @Test
    void dca_depositOnly_addsDepositAndStartAmount() {
        stub(StrategyType.DCA, BigDecimal.TEN, new BigDecimal("20.0000"), null);

        service.inject(strategyId, userId, new InjectCapitalCommand(new BigDecimal("300.00"), null, null), null);

        assertThat(updatedBalance().deposit()).isEqualByComparingTo("800.00");
        verify(strategyCycleStore).updateStartAmount(cycleId, new BigDecimal("1300.00"));
    }

    @Test
    void dca_sharesAllowed_weightedAverage() {
        stub(StrategyType.DCA, BigDecimal.TEN, new BigDecimal("20.0000"), null);

        service.inject(strategyId, userId, new InjectCapitalCommand(null, 5, new BigDecimal("30.00")), null);

        AccountBalance p = updatedBalance();
        assertThat(p.holdings()).isEqualByComparingTo("15");
        assertThat(p.avgPrice()).isEqualByComparingTo("23.33"); // (200 + 150) / 15
        verify(strategyCycleStore).updateStartAmount(cycleId, new BigDecimal("1150.00"));
    }

    @Test
    void rejects_endedCycle() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), LocalDate.of(2026, 2, 1));
        assertThatThrownBy(() -> service.inject(strategyId, userId, new InjectCapitalCommand(BigDecimal.ONE, null, null), null))
                .isInstanceOf(IllegalStateException.class).hasMessage("진행 중인 사이클이 없어 투자금을 추가할 수 없습니다.");
        verify(strategyCycleStore, never()).lockForUpdate(any());
    }

    // ===== 투자금 인출 — 기본 stub: deposit 500.00, startAmount 1000.00, FIXED 시계(오늘 2026-01-06, 다음 거래일 2026-01-07) =====
    private static final LocalDate TODAY = LocalDate.of(2026, 1, 6);
    private static final LocalDate NEXT = LocalDate.of(2026, 1, 7);

    private Order order(LocalDate date, OrderDirection direction, String price, String quantity) {
        return anOrder()
                .id(null)
                .accountId(accountId)
                .strategyCycleId(cycleId)
                .tradeDate(date)
                .direction(direction)
                .quantity(new BigDecimal(quantity))
                .price(new BigDecimal(price))
                .build();
    }

    private Order cancelled(LocalDate date, OrderDirection direction, String price, String quantity, String externalOrderId, String leg) {
        return anOrder()
                .id(null)
                .accountId(accountId)
                .strategyCycleId(cycleId)
                .tradeDate(date)
                .orderType(OrderType.LIMIT)
                .timing(OrderTiming.AT_OPEN)
                .direction(direction)
                .orderLeg(leg)
                .quantity(new BigDecimal(quantity))
                .price(new BigDecimal(price))
                .status(OrderStatus.CANCELLED)
                .externalOrderId(externalOrderId)
                .build();
    }

    private Order cancelledFilled(LocalDate date, String price, String quantity, String filledQuantity, String filledPrice) {
        return anOrder()
                .id(null)
                .accountId(accountId)
                .strategyCycleId(cycleId)
                .tradeDate(date)
                .orderType(OrderType.LIMIT)
                .timing(OrderTiming.AT_OPEN)
                .orderLeg("LOC_BUY")
                .quantity(new BigDecimal(quantity))
                .price(new BigDecimal(price))
                .status(OrderStatus.CANCELLED)
                .externalOrderId("E1")
                .filledQuantity(new BigDecimal(filledQuantity))
                .filledPrice(filledPrice == null ? null : new BigDecimal(filledPrice))
                .build();
    }

    private void withdrawRejected(String amount, Class<? extends RuntimeException> type, String message) {
        assertThatThrownBy(() -> withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(new BigDecimal(amount), null)))
                .isInstanceOf(type).hasMessage(message);
        verify(cyclePositionStore, never()).updateBalance(any(), any());
        verify(strategyCycleStore, never()).updateStartAmount(any(), any());
    }

    @Test
    void withdraw_success_reducesDepositAndStartAmount_keepsHoldingsAndAvg() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), null);

        withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(new BigDecimal("200.00"), null));

        AccountBalance p = updatedBalance();
        assertThat(p.deposit()).isEqualByComparingTo("300.00");
        assertThat(p.holdings()).isEqualByComparingTo("10");
        assertThat(p.avgPrice()).isEqualByComparingTo("20.0000");
        verify(strategyCycleStore).updateStartAmount(cycleId, new BigDecimal("800.00"));
        verify(eventPublisher).publishEvent(new StrategyCapitalChangedEvent(userId));
    }

    @Test
    void withdraw_infinite_exactlyAvailable_succeeds() {
        stub(StrategyType.INFINITE, BigDecimal.TEN, new BigDecimal("20.0000"), null);

        withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(new BigDecimal("500.00"), null));

        assertThat(updatedBalance().deposit()).isEqualByComparingTo("0.00");
        verify(strategyCycleStore).updateStartAmount(cycleId, new BigDecimal("500.00"));
    }

    // 인출 후 INFINITE 최소 시드(CQ-63): 전일종가 60, 분할 20 → 최소 2,400. 시작금액 3,000에서 인출
    private void stubInfiniteWithdrawal() {
        stub(StrategyType.INFINITE, BigDecimal.ZERO, null, null);
        when(strategyCycleStore.requireLatestByStrategyId(strategyId)).thenReturn(aStrategyCycle()
                .id(cycleId)
                .strategyId(strategyId)
                .strategyVersionId(UUID.randomUUID())
                .startAmount(new BigDecimal("3000.00"))
                .startDate(LocalDate.of(2026, 1, 1))
                .build());
        when(cyclePositionStore.findLatestOne(cycleId)).thenReturn(Optional.of(aCyclePosition()
                .id(latestId)
                .strategyCycleId(cycleId)
                .deposit(new BigDecimal("3000.00"))
                .closingPrice(new BigDecimal("30.00"))
                .holdings(BigDecimal.ZERO)
                .build()));
        when(strategyStore.findActiveInfiniteDetail(strategyId))
                .thenReturn(Optional.of(new StrategyInfiniteDetail(UUID.randomUUID(), 20)));
    }

    @Test
    void withdraw_infinite_belowMinSeed_rejected() {
        stubInfiniteWithdrawal();
        when(marketData.requireLatestClose(eq(StrategyTicker.SOXL))).thenReturn(new BigDecimal("60"));

        withdrawRejected("600.01", IllegalArgumentException.class, "최소 투자금 $2,400.00 이상이 필요합니다.");
    }

    @Test
    void withdraw_infinite_atMinSeed_succeeds() {
        stubInfiniteWithdrawal();
        when(marketData.requireLatestClose(eq(StrategyTicker.SOXL))).thenReturn(new BigDecimal("60"));

        withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(new BigDecimal("600.00"), null));

        verify(strategyCycleStore).updateStartAmount(cycleId, new BigDecimal("2400.00"));
    }

    @Test
    void withdraw_infinite_priceFetchFails_skipsMinCheck() {
        stubInfiniteWithdrawal();
        when(marketData.requireLatestClose(eq(StrategyTicker.SOXL))).thenThrow(new RuntimeException("시세 장애"));

        withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(new BigDecimal("1000.00"), null));

        verify(strategyCycleStore).updateStartAmount(cycleId, new BigDecimal("2000.00"));
    }

    @Test
    void withdraw_infinite_invalidAmount_rejectedBeforePriceFetch() {
        stub(StrategyType.INFINITE, BigDecimal.ZERO, null, null);

        assertThatThrownBy(() -> withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(new BigDecimal("1.234"), null)))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("금액은 소수 2자리까지 입력할 수 있습니다.");
        verifyNoInteractions(marketData); // 싼 검증이 외부 시세 호출보다 먼저
    }

    @Test
    void withdraw_rejects_nonPositiveAmount() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        withdrawRejected("0", IllegalArgumentException.class, "투자금 인출 금액은 0보다 커야 합니다.");
        assertThatThrownBy(() -> withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(null, null)))
                .isInstanceOf(com.kista.tradingcore.trading.domain.model.FieldRejectedException.class).hasMessage("인출할 예수금 또는 주식을 입력해야 합니다.");
    }

    @Test
    void withdraw_rejects_endedCycle_beforeLock() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), LocalDate.of(2026, 2, 1));
        withdrawRejected("100", IllegalStateException.class, "진행 중인 사이클이 없어 투자금을 인출할 수 없습니다.");
        verify(strategyCycleStore, never()).lockForUpdate(any());
    }

    @Test
    void withdraw_rejects_cycleEndedWhileWaitingForLock() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        StrategyCycle open = strategyCycleStore.requireLatestByStrategyId(strategyId);
        StrategyCycle ended = aStrategyCycle()
                .id(cycleId)
                .strategyId(strategyId)
                .strategyVersionId(open.strategyVersionId())
                .startAmount(open.startAmount())
                .startDate(open.startDate())
                .endDate(LocalDate.of(2026, 2, 1))
                .build();
        when(strategyCycleStore.requireLatestByStrategyId(strategyId)).thenReturn(open, ended);
        withdrawRejected("100", IllegalStateException.class, "진행 중인 사이클이 없어 투자금을 인출할 수 없습니다.");
    }

    @Test
    void withdraw_rejects_overLedgerDeposit() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        withdrawRejected("500.01", IllegalArgumentException.class,
                "투자금 인출 금액이 인출 가능액 $500.00를 초과합니다. 장부 예수금에서 체결 전 매수 주문 금액과 장중 취소 전에 체결된 매수 금액을 뺀 만큼 인출할 수 있습니다.");
        verify(strategyCycleStore, never()).saveCapitalEvent(any());
    }

    @Test
    void withdraw_rejects_overAvailableAfterSubtractingTodayAndNextTradeDateBuys_sellIgnored() {
        stub(StrategyType.INFINITE, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        when(orderStore.findPlannedOrPlacedByCycleAndDate(cycleId, TODAY)).thenReturn(List.of(
                order(TODAY, OrderDirection.BUY, "10.00", "10"),    // 100
                order(TODAY, OrderDirection.SELL, "50.00", "100"))); // SELL은 차감 안 함
        when(orderStore.findPlannedOrPlacedByCycleAndDate(cycleId, NEXT)).thenReturn(List.of(
                order(NEXT, OrderDirection.BUY, "25.00", "4")));    // 100

        // 가용 = 500 − 100 − 100 = 300
        withdrawRejected("300.01", IllegalArgumentException.class,
                "투자금 인출 금액이 인출 가능액 $300.00를 초과합니다. 장부 예수금에서 체결 전 매수 주문 금액과 장중 취소 전에 체결된 매수 금액을 뺀 만큼 인출할 수 있습니다.");
        withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(new BigDecimal("300.00"), null));
        assertThat(updatedBalance().deposit()).isEqualByComparingTo("200.00");
    }

    @Test
    void withdraw_committedBuysExceedLedger_showsZeroAvailable() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        when(orderStore.findPlannedOrPlacedByCycleAndDate(cycleId, TODAY)).thenReturn(List.of());
        when(orderStore.findPlannedOrPlacedByCycleAndDate(cycleId, NEXT)).thenReturn(List.of(
                order(NEXT, OrderDirection.BUY, "100.00", "6"))); // 600 > 장부 500
        withdrawRejected("1", IllegalArgumentException.class,
                "투자금 인출 금액이 인출 가능액 $0.00를 초과합니다. 장부 예수금에서 체결 전 매수 주문 금액과 장중 취소 전에 체결된 매수 금액을 뺀 만큼 인출할 수 있습니다.");
    }

    // 시작 금액을 작게 둔 사이클 — 장부 예수금(500)은 충분하지만 원금 인출로 시작 금액이 0 이하가 되는 경우
    private void stubSmallStartAmount(String startAmount) {
        when(strategyCycleStore.requireLatestByStrategyId(strategyId)).thenReturn(aStrategyCycle()
                .id(cycleId)
                .strategyId(strategyId)
                .strategyVersionId(UUID.randomUUID())
                .startAmount(new BigDecimal(startAmount))
                .startDate(LocalDate.of(2026, 1, 1))
                .build());
    }

    @Test
    @DisplayName("무한매수 외 전략 — 시작 금액이 0 이하가 되는 인출도 허용하고 시작 금액은 0에서 멈춘다")
    void withdraw_nonInfinite_startAmountBelowZero_floorsAtZero() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        stubSmallStartAmount("300.00");

        withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(new BigDecimal("400.00"), null));

        assertThat(updatedBalance().deposit()).isEqualByComparingTo("100.00");
        verify(strategyCycleStore).updateStartAmount(cycleId, new BigDecimal("0.00"));
        assertEvent(savedEvent(), CycleCapitalEvent.Kind.WITHDRAW, "-400.00", "0", "-400.00"); // 이력은 실제 인출 원금 그대로
    }

    @Test
    @DisplayName("시작 금액 0에서 현금을 추가하면 시작 금액을 남은 장부가 + 추가액으로 다시 잡는다(재투자 0% 시드가 추가액으로 줄지 않게)")
    void inject_depositAfterStartAmountZero_rebasesToLedgerCostPlusInjection() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), null); // 장부가 = 예수금 500 + 20 × 10 = 700
        stubSmallStartAmount("0.00");

        service.inject(strategyId, userId, new InjectCapitalCommand(new BigDecimal("100.00"), null, null), null);

        verify(strategyCycleStore).updateStartAmount(cycleId, new BigDecimal("800.00"));
        assertEvent(savedEvent(), CycleCapitalEvent.Kind.INJECT, "100.00", "0", "100.00"); // 이력은 실제 추가 원금만
    }

    @Test
    @DisplayName("시작 금액 0에서 주식을 추가해도 남은 장부가 + 추가 매입원가로 다시 잡는다")
    void inject_sharesAfterStartAmountZero_rebasesToLedgerCostPlusInjectedCost() {
        stub(StrategyType.DCA, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        stubSmallStartAmount("0.00");

        service.inject(strategyId, userId, new InjectCapitalCommand(null, 5, new BigDecimal("40.00")), null);

        verify(strategyCycleStore).updateStartAmount(cycleId, new BigDecimal("900.00")); // 700 + 5 × 40
        assertEvent(savedEvent(), CycleCapitalEvent.Kind.INJECT, "0", "5", "200");
    }

    @Test
    @DisplayName("시작 금액 0·보유 0(평단 없음)에서 추가하면 남은 예수금 + 추가액")
    void inject_afterStartAmountZero_noHoldings_rebasesToDepositPlusInjection() {
        stub(StrategyType.PRIVACY, BigDecimal.ZERO, null, null);
        stubSmallStartAmount("0.00");

        service.inject(strategyId, userId, new InjectCapitalCommand(new BigDecimal("100.00"), null, null), null);

        verify(strategyCycleStore).updateStartAmount(cycleId, new BigDecimal("600.00"));
    }

    @Test
    @DisplayName("VR — 롤오버 뒤 가격이 내려 평단 원가가 시작 금액보다 큰 주식 인출도 허용, 시작 금액 0")
    void vr_withdrawShares_costAboveStartAmount_floorsAtZero() {
        stubVr("10", "1000.00", 0);
        stubSmallStartAmount("50.00"); // 평단 20 × 4주 = 80 > 50

        withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 4));

        assertThat(updatedBalance().holdings()).isEqualByComparingTo("6");
        assertThat(savedCycleVr().value()).isEqualByComparingTo("600.00");
        verify(strategyCycleStore).updateStartAmount(cycleId, new BigDecimal("0.00"));
        assertEvent(savedEvent(), CycleCapitalEvent.Kind.WITHDRAW, "0", "-4", "-80");
    }

    @Test
    @DisplayName("무한매수 — 시작 금액이 다음 사이클 시드라 0 이하가 되는 인출은 거절하고 최대 인출 원금을 알려 준다")
    void withdraw_infinite_startAmountWouldBecomeNonPositive_rejectedWithMax() {
        stub(StrategyType.INFINITE, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        stubSmallStartAmount("300.00");

        withdrawRejected("300.00", IllegalArgumentException.class,
                "무한매수는 인출 후 시작 금액이 0 이하가 되면 인출할 수 없습니다. 이번에 뺄 수 있는 원금(예수금 + 평단 × 주식 수)은 최대 $299.99입니다.");
    }

    @Test
    void withdraw_locksCycleBeforeSaving() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), null);

        withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(new BigDecimal("100.00"), null));

        InOrder order = inOrder(strategyCycleStore, cyclePositionStore);
        order.verify(strategyCycleStore).lockForUpdate(cycleId);
        order.verify(cyclePositionStore).updateBalance(eq(latestId), any());
    }

    @Test
    void withdraw_availableMessage_roundsDown() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        when(orderStore.findPlannedOrPlacedByCycleAndDate(cycleId, TODAY)).thenReturn(List.of());
        when(orderStore.findPlannedOrPlacedByCycleAndDate(cycleId, NEXT)).thenReturn(List.of(
                order(NEXT, OrderDirection.BUY, "0.0033", "1000.5"))); // 3.30165 약정 → 가용 496.69835 (반올림이면 496.70)
        withdrawRejected("496.70", IllegalArgumentException.class,
                "투자금 인출 금액이 인출 가능액 $496.69를 초과합니다. 장부 예수금에서 체결 전 매수 주문 금액과 장중 취소 전에 체결된 매수 금액을 뺀 만큼 인출할 수 있습니다.");
    }

    // ===== 마감 리포트 창 가드 — FIXED(12:00 KST, 비DST postClose 06:10 이후), 기본은 미보고·오늘 주문 없음(통과) =====
    private static final String WINDOW_ADD = "마감 리포트가 끝나기 전에는 투자금을 추가할 수 없습니다.";
    private static final String WINDOW_WITHDRAW = "마감 리포트가 끝나기 전에는 투자금을 인출할 수 없습니다.";

    private void stubTodayOrder(String leg) {
        when(orderStore.findCurrentLedgerOrders(strategyId, TODAY)).thenReturn(List.of(
                order(TODAY, OrderDirection.BUY, "10.00", "1").withLeg(leg)));
    }

    @Test
    void reportWindow_rejectsInjectAndWithdraw_whenAfterPostCloseUnreportedWithStrategyOrder() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        stubTodayOrder("LOC_BUY");

        assertThatThrownBy(() -> service.inject(strategyId, userId, new InjectCapitalCommand(BigDecimal.ONE, null, null), null))
                .isInstanceOf(IllegalStateException.class).hasMessage(WINDOW_ADD);
        assertThatThrownBy(() -> withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(BigDecimal.ONE, null)))
                .isInstanceOf(IllegalStateException.class).hasMessage(WINDOW_WITHDRAW);
        verify(cyclePositionStore, never()).updateBalance(any(), any());
        verify(strategyCycleStore, never()).updateStartAmount(any(), any());
    }

    @Test
    void reportWindow_passes_whenAlreadyReported() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        when(batchRunStore.isReported(TODAY, strategyId)).thenReturn(true);

        service.inject(strategyId, userId, new InjectCapitalCommand(BigDecimal.ONE, null, null), null);
        verify(cyclePositionStore).updateBalance(eq(latestId), any());
    }

    @Test
    void reportWindow_passes_whenOnlyUnknownLegOrdersToday() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        stubTodayOrder(Order.UNKNOWN_LEG);

        withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(new BigDecimal("100.00"), null));
        verify(cyclePositionStore).updateBalance(eq(latestId), any());
    }

    private void stubPausedStrategy() {
        when(strategyStore.findByIdOrThrow(strategyId)).thenReturn(
                aStrategy()
                        .id(strategyId)
                        .accountId(accountId)
                        .type(StrategyType.PRIVACY)
                        .status(StrategyStatus.PAUSED)
                        .build());
    }

    @Test
    void reportWindow_passes_whenPausedAndOrdersNeverPlaced() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        stubPausedStrategy();
        stubTodayOrder("LOC_BUY"); // 접수 안 된 PLANNED 주문 — 정지 전략은 마감 리포트 대상 아님

        service.inject(strategyId, userId, new InjectCapitalCommand(BigDecimal.ONE, null, null), null);
        verify(cyclePositionStore).updateBalance(eq(latestId), any());
    }

    @Test
    void reportWindow_rejects_whenPausedWithPlacedOrder() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        stubPausedStrategy();
        when(orderStore.findCurrentLedgerOrders(strategyId, TODAY)).thenReturn(List.of(
                order(TODAY, OrderDirection.BUY, "10.00", "1").withLeg("LOC_BUY").withPlaced("EXT-1")));

        assertThatThrownBy(() -> service.inject(strategyId, userId, new InjectCapitalCommand(BigDecimal.ONE, null, null), null))
                .isInstanceOf(IllegalStateException.class).hasMessage(WINDOW_ADD);
    }

    @Test
    void reportWindow_passes_beforePostClose() {
        // 2026-01-06 04:00 KST(= 2026-01-05T19:00Z) — 비DST postClose 06:10 이전
        service = newService(Clock.fixed(Instant.parse("2026-01-05T19:00:00Z"), FixedClockTestConfig.FIXED.getZone()));
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), null);

        service.inject(strategyId, userId, new InjectCapitalCommand(BigDecimal.ONE, null, null), null);
        verify(cyclePositionStore).updateBalance(eq(latestId), any());
    }

    @Test
    void earlyCloseReportWindowRejectsInjectionBeforeRegularPostClose() {
        LocalDate date = LocalDate.of(2026, 1, 6);
        Instant close = date.atTime(3, 0).atZone(TimeZones.KST).toInstant();
        service = newService(Clock.fixed(close.plusSeconds(600), TimeZones.KST));
        when(marketCalendarPort.findSession(date)).thenReturn(Optional.of(new MarketSessionTimes(close.minusSeconds(12600), close)));
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        stubTodayOrder("LOC_BUY");

        assertThatThrownBy(() -> service.inject(strategyId, userId, new InjectCapitalCommand(BigDecimal.ONE, null, null), null))
                .isInstanceOf(IllegalStateException.class).hasMessage(WINDOW_ADD);
        verify(cyclePositionStore, never()).updateBalance(any(), any());
    }

    @Test
    void withdrawalIncludesNextTradeDateAfterEarlyCloseCutoff() {
        LocalDate date = LocalDate.of(2026, 1, 6);
        Instant close = date.atTime(3, 0).atZone(TimeZones.KST).toInstant();
        service = newService(Clock.fixed(close.minusSeconds(900), TimeZones.KST));
        when(marketCalendarPort.findSession(date)).thenReturn(Optional.of(new MarketSessionTimes(close.minusSeconds(12600), close)));
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        when(orderStore.findPlannedOrPlacedByCycleAndDate(cycleId, date)).thenReturn(List.of()); // 오늘 후보는 주문 없음
        when(orderStore.findPlannedOrPlacedByCycleAndDate(cycleId, date.plusDays(1))).thenReturn(List.of(
                order(date.plusDays(1), OrderDirection.BUY, "100.00", "1").withLeg("LOC_BUY")));

        assertThatThrownBy(() -> service.withdraw(strategyId, userId, new WithdrawCapitalCommand(new BigDecimal("401.00"), null), BigDecimal.ZERO))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("인출 가능액");
        verify(cyclePositionStore, never()).updateBalance(any(), any());
    }

    @Test
    void withdraw_subtractsCancelledPlacedBuysOfUnreportedDates() {
        stub(StrategyType.INFINITE, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        when(orderStore.findCancelledByCycleAndDate(cycleId, TODAY)).thenReturn(List.of(
                cancelled(TODAY, OrderDirection.BUY, "10.00", "10", "E1", "LOC_BUY")));  // 100
        when(orderStore.findCancelledByCycleAndDate(cycleId, NEXT)).thenReturn(List.of(
                cancelled(NEXT, OrderDirection.BUY, "20.00", "5", "E2", "LOC_BUY")));    // 100

        // 가용 = 500 − 100 − 100 = 300
        withdrawRejected("300.01", IllegalArgumentException.class,
                "투자금 인출 금액이 인출 가능액 $300.00를 초과합니다. 장부 예수금에서 체결 전 매수 주문 금액과 장중 취소 전에 체결된 매수 금액을 뺀 만큼 인출할 수 있습니다.");
    }

    @Test
    void withdraw_ignoresCancelledOfReportedDate() {
        stub(StrategyType.INFINITE, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        when(batchRunStore.isReported(TODAY, strategyId)).thenReturn(true); // 체결분이 이미 장부에 반영됨
        lenient(orderStore.findCancelledByCycleAndDate(cycleId, TODAY)).thenReturn(List.of(
                cancelled(TODAY, OrderDirection.BUY, "10.00", "10", "E1", "LOC_BUY")));

        withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(new BigDecimal("500.00"), null));

        verify(orderStore, never()).findCancelledByCycleAndDate(cycleId, TODAY);
        assertThat(updatedBalance().deposit()).isEqualByComparingTo("0.00");
    }

    @Test
    void withdraw_ignoresCancelledBeforePlacement_sell_unknownLeg() {
        stub(StrategyType.INFINITE, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        when(orderStore.findCancelledByCycleAndDate(cycleId, TODAY)).thenReturn(List.of(
                cancelled(TODAY, OrderDirection.BUY, "10.00", "10", null, "LOC_BUY"),            // 접수 전 취소
                cancelled(TODAY, OrderDirection.SELL, "10.00", "10", "E1", "LOC_SELL"),          // SELL
                cancelled(TODAY, OrderDirection.BUY, "10.00", "10", "E2", Order.UNKNOWN_LEG)));  // 수동 보정 행

        withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(new BigDecimal("500.00"), null));

        assertThat(updatedBalance().deposit()).isEqualByComparingTo("0.00");
    }

    @Test
    void withdraw_subtractsOnlyRecordedFillOfCancelledBuy() {
        stub(StrategyType.INFINITE, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        when(orderStore.findCancelledByCycleAndDate(cycleId, TODAY)).thenReturn(List.of(
                cancelledFilled(TODAY, "10.00", "10", "3", "9.50"),   // 체결 28.50
                cancelledFilled(TODAY, "10.00", "10", "0", null)));   // 미체결 0

        // 가용 = 500 − 28.50 = 471.50 (주문 금액 전체 100 × 2가 아님)
        withdrawRejected("471.51", IllegalArgumentException.class,
                "투자금 인출 금액이 인출 가능액 $471.50를 초과합니다. 장부 예수금에서 체결 전 매수 주문 금액과 장중 취소 전에 체결된 매수 금액을 뺀 만큼 인출할 수 있습니다.");
    }

    // ===== 주식 인출(전 전략) · VR 현재 사이클 in-place =====
    private final UUID vrVersionId = UUID.randomUUID();

    private void stubVr(String holdings, String value, int recurringAmount) {
        when(strategyStore.findByIdOrThrow(strategyId)).thenReturn(
                aStrategy().id(strategyId).accountId(accountId).type(StrategyType.VR).ticker(StrategyTicker.TQQQ).build());
        lenient(strategyCycleStore.requireLatestByStrategyId(strategyId)).thenReturn(aStrategyCycle()
                .id(cycleId).strategyId(strategyId).strategyVersionId(vrVersionId)
                .startAmount(new BigDecimal("1000.00")).startDate(LocalDate.of(2026, 1, 1)).build());
        lenient(cyclePositionStore.findLatestOne(cycleId)).thenReturn(Optional.of(aCyclePosition()
                .id(latestId).strategyCycleId(cycleId).deposit(new BigDecimal("500.00"))
                .closingPrice(new BigDecimal("30.00")).avgPrice(new BigDecimal("20.0000")).holdings(new BigDecimal(holdings)).build()));
        lenient(strategyCycleStore.findVrDetail(cycleId)).thenReturn(Optional.of(
                new StrategyCycleVrDetail(cycleId, new BigDecimal(value), 10, new BigDecimal("0.75"), 6L)));
        lenient(strategyStore.findActiveVrDetail(strategyId)).thenReturn(Optional.of(
                new StrategyVrDetail(vrVersionId, 2, new BigDecimal("15.00"), recurringAmount,
                        10, 52, 26, 15, new BigDecimal("0.75"), 52, 26, new BigDecimal("0.50"))));
    }

    private StrategyCycleVrDetail savedCycleVr() {
        ArgumentCaptor<StrategyCycleVrDetail> c = ArgumentCaptor.forClass(StrategyCycleVrDetail.class);
        verify(strategyCycleStore).saveVrDetail(c.capture());
        return c.getValue();
    }

    @Test
    @DisplayName("주식 인출 — 보유·원금은 평단 기준으로 줄고 평단은 그대로, 이력은 보유 −N·원금 −평단×N")
    void withdrawShares_reducesHoldingsAndPrincipalAtAvgCost() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), null);

        withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 4));

        AccountBalance p = updatedBalance();
        assertThat(p.holdings()).isEqualByComparingTo("6");
        assertThat(p.avgPrice()).isEqualByComparingTo("20.0000");
        assertThat(p.deposit()).isEqualByComparingTo("500.00");
        verify(strategyCycleStore).updateStartAmount(cycleId, new BigDecimal("920.00"));
        assertEvent(savedEvent(), CycleCapitalEvent.Kind.WITHDRAW, "0", "-4", "-80");
    }

    @Test
    @DisplayName("예수금·주식 함께 인출 — 원금 = 예수금 + 평단×수량")
    void withdrawCashAndShares_bothApplied() {
        stub(StrategyType.DCA, BigDecimal.TEN, new BigDecimal("20.0000"), null);

        withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(new BigDecimal("100.00"), 2));

        AccountBalance p = updatedBalance();
        assertThat(p.holdings()).isEqualByComparingTo("8");
        assertThat(p.deposit()).isEqualByComparingTo("400.00");
        verify(strategyCycleStore).updateStartAmount(cycleId, new BigDecimal("860.00"));
        assertEvent(savedEvent(), CycleCapitalEvent.Kind.WITHDRAW, "-100", "-2", "-140");
    }

    @Test
    @DisplayName("주식 인출 — 체결 전 매도 수량과 장중 취소 매도의 체결 수량은 인출할 수 없다")
    void withdrawShares_rejectsOverWithdrawableAfterPendingSells() {
        stub(StrategyType.INFINITE, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        when(orderStore.findPlannedOrPlacedByCycleAndDate(cycleId, TODAY)).thenReturn(List.of(
                order(TODAY, OrderDirection.SELL, "30.00", "3"),
                order(TODAY, OrderDirection.BUY, "10.00", "5")));  // BUY는 수량 약정이 아님
        when(orderStore.findCancelledByCycleAndDate(cycleId, TODAY)).thenReturn(List.of(
                cancelled(TODAY, OrderDirection.SELL, "30.00", "4", "E9", "LOC_SELL"))); // 체결 수량 모름 → 주문 수량 4 전체

        // 인출 가능 = 10 − 3 − 4 = 3
        assertThatThrownBy(() -> withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 4)))
                .isInstanceOf(FieldRejectedException.class)
                .hasMessage("인출 주식 수가 인출 가능 수량 3주를 초과합니다. 보유 수량에서 체결 전 매도 주문 수량과 장중 취소 전에 체결된 매도 수량을 뺀 만큼 인출할 수 있습니다.");
        verify(cyclePositionStore, never()).updateBalance(any(), any());

        withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 3));
        assertThat(updatedBalance().holdings()).isEqualByComparingTo("7");
    }

    @Test
    @DisplayName("무한매수 전량 주식 인출 — 같은 트랜잭션에서 사이클을 끝내고(종료 원장 = 남은 예수금) 커밋 뒤 새 사이클을 연다. 리버스모드였다면 일반 모드로 바꾼다")
    void withdrawAllShares_infinite_endsCycleAndRestarts() {
        stub(StrategyType.INFINITE, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        when(cyclePositionStore.findLatestInfiniteDetails(cycleId, 1)).thenReturn(List.of(new CyclePositionInfiniteDetail(latestId, true)));

        withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 10));

        AccountBalance p = updatedBalance();
        assertThat(p.holdings()).isEqualByComparingTo("0");
        assertThat(p.avgPrice()).isNull();
        verify(cyclePositionStore).saveInfiniteDetail(new CyclePositionInfiniteDetail(latestId, false));
        InOrder order = inOrder(strategyCycleStore, cycleRestarter);
        order.verify(strategyCycleStore).updateStartAmount(cycleId, new BigDecimal("800.00")); // 1000 − 평단 20 × 10
        order.verify(strategyCycleStore).saveCapitalEvent(any());
        order.verify(strategyCycleStore).markEnded(cycleId, new BigDecimal("500.00"), TODAY); // 남은 예수금, 오늘 KST
        order.verify(cycleRestarter).restart(org.mockito.ArgumentMatchers.argThat(a -> a.id().equals(accountId)), any(StrategyCycle.class));
    }

    @Test
    @DisplayName("무한매수 일부 주식 인출(10주 중 9주) — 사이클을 유지하고 새 사이클을 열지 않는다")
    void withdrawSomeShares_infinite_keepsCycle() {
        stub(StrategyType.INFINITE, BigDecimal.TEN, new BigDecimal("20.0000"), null);

        withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 9));

        assertThat(updatedBalance().holdings()).isEqualByComparingTo("1");
        verify(strategyCycleStore, never()).markEnded(any(), any(), any());
        verifyNoInteractions(cycleRestarter);
    }

    @Test
    @DisplayName("무한매수 예수금만 인출 — 보유 0주인 사이클(0회차 전)도 끝내지 않는다")
    void withdrawCash_infinite_zeroHoldings_keepsCycle() {
        stub(StrategyType.INFINITE, BigDecimal.ZERO, null, null);

        withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(new BigDecimal("100.00"), null));

        verify(strategyCycleStore, never()).markEnded(any(), any(), any());
        verifyNoInteractions(cycleRestarter);
    }

    @Test
    @DisplayName("무한매수 전량 주식 인출 거절 — 오늘·다음 거래일에 체결 전 주문이 있으면(매수 포함) 막고 아무것도 쓰지 않는다")
    void withdrawAllShares_infinite_rejectedWhileOrdersPending() {
        stub(StrategyType.INFINITE, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        lenient(orderStore.findByStrategyId(strategyId, TODAY, TODAY)).thenReturn(List.of());
        when(orderStore.findByStrategyId(strategyId, NEXT, NEXT)).thenReturn(List.of(
                order(NEXT, OrderDirection.BUY, "20.00", "5").withLeg("LOC_BUY").withPlaced("EXT-1"))); // 개장 배치가 미리 접수한 다음 거래일 매수

        assertThatThrownBy(() -> withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 10)))
                .isInstanceOf(FieldRejectedException.class)
                .hasMessage("체결 전 주문이 있어 보유 주식을 모두 인출할 수 없습니다. 주문을 취소하거나 마감 리포트가 끝난 뒤 다시 시도하면 됩니다.");
        verify(cyclePositionStore, never()).updateBalance(any(), any());
        verify(strategyCycleStore, never()).markEnded(any(), any(), any());
        verifyNoInteractions(cycleRestarter);
    }

    @Test
    @DisplayName("무한매수 전량 주식 인출 거절 — 리포트가 끝난 날이라도 접수 결과를 모르는 주문이 남아 있으면 막는다")
    void withdrawAllShares_infinite_rejectedWhileReportedDayOrderLive() {
        stub(StrategyType.INFINITE, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        lenient(batchRunStore.isReported(TODAY, strategyId)).thenReturn(true);
        when(orderStore.findPlannedOrPlacedByCycleAndDate(cycleId, TODAY)).thenReturn(List.of(order(TODAY, OrderDirection.BUY, "20.00", "5")));

        assertThatThrownBy(() -> withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 10)))
                .isInstanceOf(FieldRejectedException.class).hasMessageStartingWith("체결 전 주문이 있어");
        verify(strategyCycleStore, never()).markEnded(any(), any(), any());
    }

    @Test
    @DisplayName("무한매수 전량 주식 인출 거절 — 리포트 전에 취소된 매수의 체결분이 있거나 체결량을 모르면 막고, 체결 0이면 통과한다")
    void withdrawAllShares_infinite_rejectedWhileCancelledBuyFillUnreported() {
        stub(StrategyType.INFINITE, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        Order unknownFill = cancelled(TODAY, OrderDirection.BUY, "20.00", "5", "E1", "LOC_BUY"); // 체결량 모름
        when(orderStore.findByStrategyId(strategyId, TODAY, TODAY)).thenReturn(List.of(unknownFill));

        assertThatThrownBy(() -> withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 10)))
                .isInstanceOf(FieldRejectedException.class)
                .hasMessage("취소 전에 체결된 주문이 아직 장부에 반영되지 않아 보유 주식을 모두 인출할 수 없습니다. 마감 리포트가 끝난 뒤 다시 시도하면 됩니다.");

        when(orderStore.findByStrategyId(strategyId, TODAY, TODAY)).thenReturn(List.of(cancelledFilled(TODAY, "20.00", "5", "2", "20.00")));
        assertThatThrownBy(() -> withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 10)))
                .isInstanceOf(FieldRejectedException.class);
        verify(cyclePositionStore, never()).updateBalance(any(), any());

        when(orderStore.findByStrategyId(strategyId, TODAY, TODAY)).thenReturn(List.of(cancelledFilled(TODAY, "20.00", "5", "0", null))); // 체결 0으로 확인됨
        withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 10));
        verify(strategyCycleStore).markEnded(eq(cycleId), any(), eq(TODAY));
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.EnumSource(value = StrategyType.class, names = {"DCA", "PRIVACY"})
    @DisplayName("DCA·PRIVACY 전량 주식 인출 — 지금처럼 사이클을 유지한다(VR은 전량 인출 자체를 막는다)")
    void withdrawAllShares_nonInfinite_keepsCycle(StrategyType type) {
        stub(type, BigDecimal.TEN, new BigDecimal("20.0000"), null);

        withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 10));

        assertThat(updatedBalance().holdings()).isEqualByComparingTo("0");
        verify(strategyCycleStore, never()).markEnded(any(), any(), any());
        verifyNoInteractions(cycleRestarter);
    }

    // 100주·평단 200·예수금 500, 20분할(기본) — 추가 전 1회분 1,025 > 500(소진), 5,000 추가 뒤 1,275 < 5,500
    @Test
    @DisplayName("리버스 중 투자금 추가 — 추가 뒤 소진이 아니면 일반모드로 돌린다")
    void inject_infinite_releasesReverseModeWhenNoLongerFinalRound() {
        stub(StrategyType.INFINITE, new BigDecimal("100"), new BigDecimal("200.0000"), null);
        when(cyclePositionStore.findLatestInfiniteDetails(cycleId, 1)).thenReturn(List.of(new CyclePositionInfiniteDetail(latestId, true)));

        service.inject(strategyId, userId, new InjectCapitalCommand(new BigDecimal("5000.00"), null, null), null);

        verify(cyclePositionStore).saveInfiniteDetail(new CyclePositionInfiniteDetail(latestId, false));
    }

    @Test
    @DisplayName("리버스 중 투자금 추가 — 추가 뒤에도 소진이면 리버스모드를 유지한다")
    void inject_infinite_keepsReverseModeWhileFinalRound() {
        // 100주·평단 200, 예수금 510 → 1회분 (20000+510)/20 = 1025.50 > 510
        stub(StrategyType.INFINITE, new BigDecimal("100"), new BigDecimal("200.0000"), null);

        service.inject(strategyId, userId, new InjectCapitalCommand(new BigDecimal("10.00"), null, null), null);

        verify(cyclePositionStore, never()).saveInfiniteDetail(any());
    }

    @Test
    @DisplayName("무한매수 일부 주식 인출 — 리버스모드는 그대로 둔다")
    void withdrawSomeShares_infinite_keepsReverseMode() {
        stub(StrategyType.INFINITE, BigDecimal.TEN, new BigDecimal("20.0000"), null);

        withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 4));

        verify(cyclePositionStore, never()).saveInfiniteDetail(any());
        verify(cyclePositionStore, never()).findLatestInfiniteDetails(any(), anyInt());
    }

    @Test
    @DisplayName("인출 입력 — 예수금·주식 둘 다 없거나 주식 수가 0 이하이면 거절")
    void withdraw_rejectsNothingOrNonPositiveShares() {
        when(strategyStore.findByIdOrThrow(strategyId)).thenReturn(
                aStrategy().id(strategyId).accountId(accountId).type(StrategyType.PRIVACY).build());
        assertThatThrownBy(() -> withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(null, null)))
                .isInstanceOf(FieldRejectedException.class).hasMessage("인출할 예수금 또는 주식을 입력해야 합니다.");
        assertThatThrownBy(() -> withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 0)))
                .isInstanceOf(FieldRejectedException.class).hasMessage("인출 주식 수는 1 이상이어야 합니다.");
    }

    @Test
    @DisplayName("VR 현금 추가 — 새 사이클 없이 장부만 늘리고 V는 그대로")
    void vr_injectCash_inPlace_keepsValue() {
        stubVr("10", "1000.00", 0);

        service.inject(strategyId, userId, new InjectCapitalCommand(new BigDecimal("300.00"), null, null), null);

        assertThat(updatedBalance().deposit()).isEqualByComparingTo("800.00");
        verify(strategyCycleStore).updateStartAmount(cycleId, new BigDecimal("1300.00"));
        verify(strategyCycleStore, never()).saveVrDetail(any());
        verify(strategyCycleStore, never()).markEnded(any(), any(), any());
    }

    @Test
    @DisplayName("VR 주식 추가 — V += 수량×현재가, 평단은 입력 단가로 가중평균")
    void vr_injectShares_inPlace_addsMarketValueToV() {
        stubVr("10", "1000.00", 0);

        service.inject(strategyId, userId, new InjectCapitalCommand(null, 5, new BigDecimal("40.00")), new BigDecimal("50.00"));

        AccountBalance p = updatedBalance();
        assertThat(p.holdings()).isEqualByComparingTo("15");
        assertThat(p.avgPrice()).isEqualByComparingTo("26.67"); // (200 + 200) / 15
        StrategyCycleVrDetail vr = savedCycleVr();
        assertThat(vr.value()).isEqualByComparingTo("1250.00"); // 1000 + 5×50
        assertThat(vr.gradient()).isEqualTo(10);
        assertThat(vr.poolLimitRate()).isEqualByComparingTo("0.75");
        assertThat(vr.rampWeeks()).isEqualTo(6L); // 사이클 시작 스냅샷의 램프 주수 유지 — null로 덮으면 다음 롤오버가 옛 계산으로 돌아간다
    }

    @Test
    @DisplayName("VR 주식 추가 — V=0인데 보유 주식이 있으면 V를 0으로 둔다(첫 롤오버가 평가금으로 정함)")
    void vr_injectShares_valueZeroWithHoldings_keepsValueZero() {
        // 현금 시작 VR이 첫 롤오버 전에 산 50주 — V가 추가분 가치(1×50)로만 잡히면 다음 장 매도 사다리가 51주를 헐값에 판다
        stubVr("50", "0", 0);

        service.inject(strategyId, userId, new InjectCapitalCommand(null, 1, new BigDecimal("40.00")), new BigDecimal("50.00"));

        assertThat(updatedBalance().holdings()).isEqualByComparingTo("51");
        verify(strategyCycleStore, never()).saveVrDetail(any());
    }

    @Test
    @DisplayName("VR 주식 추가 — 0주·V=0에서 추가하면 V = 수량×현재가")
    void vr_injectShares_fromZeroHoldings_setsValueToMarketValue() {
        stubVr("0", "0", 0);

        service.inject(strategyId, userId, new InjectCapitalCommand(null, 4, new BigDecimal("40.00")), new BigDecimal("50.00"));

        assertThat(savedCycleVr().value()).isEqualByComparingTo("200.00"); // 0 + 4×50
    }

    @Test
    @DisplayName("VR 주식 인출 — V × 남은/기존 수량, 원금은 평단 기준")
    void vr_withdrawShares_inPlace_scalesValue() {
        stubVr("10", "1000.00", 0);

        withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 4));

        assertThat(updatedBalance().holdings()).isEqualByComparingTo("6");
        StrategyCycleVrDetail vr = savedCycleVr();
        assertThat(vr.value()).isEqualByComparingTo("600.00");
        assertThat(vr.rampWeeks()).isEqualTo(6L);
        verify(strategyCycleStore).updateStartAmount(cycleId, new BigDecimal("920.00"));
    }

    @Test
    @DisplayName("VR 현금 인출 — V 그대로, 새 사이클 없음")
    void vr_withdrawCash_inPlace_keepsValue() {
        stubVr("10", "1000.00", 0);

        withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(new BigDecimal("200.00"), null));

        assertThat(updatedBalance().deposit()).isEqualByComparingTo("300.00");
        verify(strategyCycleStore, never()).saveVrDetail(any());
    }

    @Test
    @DisplayName("VR 전량 주식 인출 거절 — 1주 이상 남겨야 한다")
    void vr_withdrawAllShares_rejected() {
        stubVr("10", "1000.00", 0);

        assertThatThrownBy(() -> withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 10)))
                .isInstanceOf(FieldRejectedException.class)
                .hasMessage("VR 전략은 보유 주식을 모두 인출할 수 없으니 1주 이상 남겨야 합니다.");
        verify(cyclePositionStore, never()).updateBalance(any(), any());
        verify(strategyCycleStore, never()).saveVrDetail(any());
    }

    @Test
    @DisplayName("VR 인출식 — 인출 후 V + 예수금이 최소자산보다 작으면 거절")
    void vr_withdrawalPlan_belowRequiredAssets_rejected() {
        stubVr("10", "1000.00", -100); // 필요 자산 = 100 × 100 × 4 / 2 = 20,000

        assertThatThrownBy(() -> withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(new BigDecimal("100.00"), null)))
                .isInstanceOf(IllegalArgumentException.class);
        verify(cyclePositionStore, never()).updateBalance(any(), any());
    }

    // 최소 시드 2,400(전일종가 60 × 분할 20 × 2) — 시작 금액·예수금·보유(평단 100)·재투자 비율
    private void stubMinSeed(String startAmount, String deposit, int holdings, int reinvestPercent) {
        when(strategyStore.findByIdOrThrow(strategyId)).thenReturn(aStrategy().id(strategyId).accountId(accountId)
                .type(StrategyType.INFINITE).cycleRestart(new CycleRestartPolicy(true, reinvestPercent)).build());
        when(strategyCycleStore.requireLatestByStrategyId(strategyId)).thenReturn(aStrategyCycle().id(cycleId).strategyId(strategyId)
                .strategyVersionId(UUID.randomUUID()).startAmount(new BigDecimal(startAmount)).startDate(LocalDate.of(2026, 1, 1)).build());
        when(cyclePositionStore.findLatestOne(cycleId)).thenReturn(Optional.of(aCyclePosition().id(latestId).strategyCycleId(cycleId)
                .deposit(new BigDecimal(deposit)).closingPrice(new BigDecimal("60.00"))
                .avgPrice(holdings == 0 ? null : new BigDecimal("100.00")).holdings(BigDecimal.valueOf(holdings)).build()));
        when(strategyStore.findActiveInfiniteDetail(strategyId)).thenReturn(Optional.of(new StrategyInfiniteDetail(UUID.randomUUID(), 20)));
        when(marketData.requireLatestClose(eq(StrategyTicker.SOXL))).thenReturn(new BigDecimal("60"));
    }

    @Test
    @DisplayName("무한매수 최소 시드 — 시작 금액이 커도 인출 후 장부가가 모자라면 거절한다")
    void withdraw_infinite_bookValueBelowMinSeed_rejected() {
        stubMinSeed("5000.00", "1500.00", 10, 100);

        withdrawRejected("1000.00", IllegalArgumentException.class, "최소 투자금 $2,400.00 이상이 필요합니다.");
    }

    @Test
    @DisplayName("무한매수 최소 시드 — 전액 재투자면 시작 금액이 최소보다 작아져도 장부가로 통과한다")
    void withdraw_infinite_reinvestAll_usesBookValue() {
        stubMinSeed("2500.00", "5000.00", 0, 100);

        withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(new BigDecimal("200.00"), null));

        verify(strategyCycleStore).updateStartAmount(cycleId, new BigDecimal("2300.00"));
    }

    @Test
    @DisplayName("무한매수 최소 시드 — 재투자 0%면 다음 시드가 시작 금액이라 거절한다")
    void withdraw_infinite_reinvestNone_nextSeedBelowMin_rejected() {
        stubMinSeed("2500.00", "5000.00", 0, 0);

        withdrawRejected("200.00", IllegalArgumentException.class, "최소 투자금 $2,400.00 이상이 필요합니다.");
    }

    @Test
    @DisplayName("무한매수 최대 인출 원금 안내 — 다음 시드가 최소 시드로 남는 금액이고, 그대로 인출하면 통과한다")
    void withdraw_infinite_maxPrincipalOut_followsNextSeed() {
        stubMinSeed("2500.00", "5000.00", 0, 50); // 다음 시드 3,750 → 최대 1,350

        withdrawRejected("2500.00", IllegalArgumentException.class,
                "무한매수는 인출 후 시작 금액이 0 이하가 되면 인출할 수 없습니다. 이번에 뺄 수 있는 원금(예수금 + 평단 × 주식 수)은 최대 $1,350.00입니다.");
        withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(new BigDecimal("1350.00"), null));

        verify(strategyCycleStore).updateStartAmount(cycleId, new BigDecimal("1150.00"));
    }

    // ── 주식분할 ──

    @Test
    void 잠금_뒤에_검사한다() {
        stub(StrategyType.PRIVACY, BigDecimal.TEN, new BigDecimal("20.0000"), null);

        service.inject(strategyId, userId, new InjectCapitalCommand(new BigDecimal("300.00"), null, null), null);

        InOrder order = inOrder(strategyCycleStore, splitGuard, cyclePositionStore);
        order.verify(strategyCycleStore).lockForUpdate(cycleId);
        order.verify(splitGuard).requireLedgerEditable(org.mockito.ArgumentMatchers.argThat(s -> s.id().equals(strategyId)));
        order.verify(cyclePositionStore).findLatestOne(cycleId); // 환산이 끝난 뒤의 최신 포지션을 읽는다
        order.verify(cyclePositionStore).updateBalance(any(), any());
    }

    @Test
    void 분할_반영_전이면_투자금_추가와_인출을_거절하고_원장을_바꾸지_않는다() {
        stub(StrategyType.INFINITE, BigDecimal.TEN, new BigDecimal("20.0000"), null);
        org.mockito.Mockito.doThrow(new IllegalStateException("분할 거절")).when(splitGuard).requireLedgerEditable(any());

        assertThatThrownBy(() -> service.inject(strategyId, userId, new InjectCapitalCommand(BigDecimal.ONE, null, null), null))
                .isInstanceOf(IllegalStateException.class).hasMessage("분할 거절");
        assertThatThrownBy(() -> withdrawal.withdraw(strategyId, userId, new WithdrawCapitalCommand(null, 10))) // 전량 인출
                .isInstanceOf(IllegalStateException.class).hasMessage("분할 거절");

        verify(cyclePositionStore, never()).updateBalance(any(), any());
        verify(strategyCycleStore, never()).updateStartAmount(any(), any());
        verify(strategyCycleStore, never()).markEnded(any(), any(), any());
        verifyNoInteractions(cycleRestarter); // 새 사이클도 열지 않는다
    }
}
