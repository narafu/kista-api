package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyInfiniteDetail;
import com.kista.tradingcore.trading.domain.model.StrategyVersion;
import com.kista.tradingcore.trading.domain.model.TradingUserProfile;
import com.kista.tradingcore.trading.domain.creation.*;
import com.kista.tradingcore.matching.domain.strategy.*;
import com.kista.tradingcore.trading.application.event.CycleCompletedEvent;
import com.kista.tradingcore.trading.application.event.CycleRotationFailedEvent;
import com.kista.tradingcore.trading.application.event.SeedShortageEvent;
import com.kista.tradingcore.trading.application.event.NewCycleStartedEvent;
import com.kista.tradingcore.trading.application.event.StrategyAutoPausedEvent;
import com.kista.tradingcore.support.TradingFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import com.kista.tradingcore.trading.domain.model.CycleRestartPolicy;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;

// 사이클 종료 후 재시작 정책(자동 시작·재투자 비율) 검증 — 최소금액 가드(InfiniteCycleOrderStrategy.MIN_DEPOSIT_MULTIPLIER=44) 포함
@ExtendWith(MockitoExtension.class)
@DisplayName("CycleRotationService 단위 테스트")
class CycleRotationServiceTest {
    @Mock StrategyStore strategyStore;
    @Mock CyclePositionStore cyclePositionStore;           // 재투자 시드 계산용 최신 포지션 조회 (읽기 전용)
    @Mock CycleSnapshotCreator cycleSnapshotCreator;    // StrategyCycle + CyclePosition 원자적 저장
    @Mock ApplicationEventPublisher eventPublisher;
    @Mock InfiniteStrategy infiniteStrategy;
    @Mock PrivacyStrategy privacyStrategy;

    CycleRotationService service;

    static final BigDecimal PRICE = new BigDecimal("22.00");
    static final UUID STRATEGY_VERSION_ID = UUID.randomUUID();

    static final TradingAccount ACCOUNT = TradingFixtures.tradingAccount(UUID.randomUUID(), UUID.randomUUID());

    static final TradingUserProfile USER = TradingFixtures.tradingUserProfile(ACCOUNT.userId());

    @BeforeEach
    void setUp() {
        ReverseInfiniteStrategy reverseStrategy = mock(ReverseInfiniteStrategy.class);
        CycleOrderStrategies cycleStrategies = new CycleOrderStrategies(List.of(
                new InfiniteCycleOrderStrategy(infiniteStrategy, reverseStrategy),
                new PrivacyCycleOrderStrategy(privacyStrategy)));
        service = new CycleRotationService(strategyStore,
                cyclePositionStore, cycleSnapshotCreator, eventPublisher, cycleStrategies);
        lenient().when(strategyStore.findActiveVersion(any()))
                .thenReturn(Optional.of(new StrategyVersion(STRATEGY_VERSION_ID, null, 1, null)));
        lenient().when(strategyStore.findActiveInfiniteDetail(any()))
                .thenReturn(Optional.of(new StrategyInfiniteDetail(STRATEGY_VERSION_ID, 20)));
    }

    // StrategyCycle — 현재 사이클 (재투자 시드 계산 기준)
    private StrategyCycle currentCycle(UUID strategyId, BigDecimal startAmount) {
        return aStrategyCycle()
                .strategyId(strategyId)
                .startAmount(startAmount)
                .startDate(LocalDate.now())
                .createdAt(Instant.now())
                .build();
    }

    private Strategy strategy(CycleRestartPolicy cycleRestart) {
        return aStrategy().accountId(ACCOUNT.id()).cycleRestart(cycleRestart).build();
    }


    private void stubLedger(Strategy strategy, StrategyCycle current, String ledger) {
        when(cyclePositionStore.findLatestOneByStrategyId(strategy.id())).thenReturn(Optional.of(
                aCyclePosition()
                        .strategyCycleId(current.id())
                        .deposit(new BigDecimal(ledger))
                        .holdings(BigDecimal.valueOf(0))
                        .build()));
    }

    @Test
    @DisplayName("재투자 0% — 원장이 시드보다 크면(수익) 시드를 유지한다")
    void reinvestNoneAfterProfitKeepsStartAmount() {
        // minRequired = 22 × 44 = 968 — 시드 1000 통과
        Strategy strategy = strategy(TradingFixtures.REINVEST_NONE);
        StrategyCycle current = currentCycle(strategy.id(), new BigDecimal("1000.00"));
        stubLedger(strategy, current, "1200");

        service.rotate(strategy, current, ACCOUNT, USER, PRICE, null);

        verify(cycleSnapshotCreator).createCycleAndSnapshot(strategy.id(), STRATEGY_VERSION_ID, new BigDecimal("1000.00"), PRICE);
        verify(eventPublisher, never()).publishEvent(any(SeedShortageEvent.class));
    }

    @Test
    @DisplayName("재투자 50% — 수익 200 중 100만 더해 1100으로 시작한다")
    void halfReinvestAddsHalfOfProfit() {
        Strategy strategy = strategy(new CycleRestartPolicy(true, 50));
        StrategyCycle current = currentCycle(strategy.id(), new BigDecimal("1000.00"));
        stubLedger(strategy, current, "1200");

        service.rotate(strategy, current, ACCOUNT, USER, PRICE, null);

        verify(cycleSnapshotCreator).createCycleAndSnapshot(strategy.id(), STRATEGY_VERSION_ID, new BigDecimal("1100.00"), PRICE);
    }

    @Test
    @DisplayName("재투자 50% — 손실이면 비율과 무관하게 원장 전액으로 시작한다")
    void halfReinvestUsesLedgerOnLoss() {
        Strategy strategy = strategy(new CycleRestartPolicy(true, 50));
        StrategyCycle current = currentCycle(strategy.id(), new BigDecimal("1000.00"));
        stubLedger(strategy, current, "800");

        service.rotate(strategy, current, ACCOUNT, USER, PRICE, null);

        verify(cycleSnapshotCreator).createCycleAndSnapshot(strategy.id(), STRATEGY_VERSION_ID, new BigDecimal("800"), PRICE);
    }

    @Test
    @DisplayName("재투자 0% — 원장이 시드보다 작으면(손실) 원장으로 시작한다")
    void reinvestNoneUsesMinOfStartAmountAndLedger() {
        Strategy strategy = strategy(TradingFixtures.REINVEST_NONE);
        StrategyCycle current = currentCycle(strategy.id(), new BigDecimal("1000.00"));
        stubLedger(strategy, current, "800");

        service.rotate(strategy, current, ACCOUNT, USER, PRICE, null);

        verify(cycleSnapshotCreator).createCycleAndSnapshot(strategy.id(), STRATEGY_VERSION_ID, new BigDecimal("800"), PRICE);
    }

    @Test
    @DisplayName("재투자 0% — 인출로 시작 금액이 0이 된 사이클은 원장 전액으로 시작한다(0 시드로 자동 정지하지 않음)")
    void reinvestNoneWithZeroStartAmountUsesWholeLedger() {
        Strategy strategy = strategy(TradingFixtures.REINVEST_NONE);
        StrategyCycle current = currentCycle(strategy.id(), new BigDecimal("0.00"));
        stubLedger(strategy, current, "1200");

        service.rotate(strategy, current, ACCOUNT, USER, PRICE, null);

        verify(cycleSnapshotCreator).createCycleAndSnapshot(strategy.id(), STRATEGY_VERSION_ID, new BigDecimal("1200"), PRICE);
        verify(strategyStore, never()).updateStatusUnlessArchived(any(), any());
    }

    @Test
    @DisplayName("재투자 0% — 최소금액 미달이어도 축소된 시드로 재등록 진행 + 관리자 알림")
    void maintain_belowMinRequired_registersAnywayAndNotifies() {
        // minRequired = 22 × 44 = 968 — 기존 500은 미달
        BigDecimal deposit = new BigDecimal("500.00");
        Strategy strategy = strategy(TradingFixtures.REINVEST_NONE);
        StrategyCycle current = currentCycle(strategy.id(), deposit);
        stubLedger(strategy, current, "600");

        service.rotate(strategy, current, ACCOUNT, USER, PRICE, null);

        verify(eventPublisher).publishEvent(new SeedShortageEvent(ACCOUNT.nickname(), StrategyTicker.SOXL, deposit, true));
        verify(cycleSnapshotCreator).createCycleAndSnapshot(strategy.id(), STRATEGY_VERSION_ID, deposit, PRICE);
    }

    @Test
    @DisplayName("재투자 0% — 직전 포지션이 없으면 시드로 대체한다")
    void maintain_noPosition_usesStartAmount() {
        Strategy strategy = strategy(TradingFixtures.REINVEST_NONE);
        StrategyCycle current = currentCycle(strategy.id(), new BigDecimal("1000.00"));
        when(cyclePositionStore.findLatestOneByStrategyId(strategy.id())).thenReturn(Optional.empty());

        service.rotate(strategy, current, ACCOUNT, USER, PRICE, null);

        verify(cycleSnapshotCreator).createCycleAndSnapshot(strategy.id(), STRATEGY_VERSION_ID, new BigDecimal("1000.00"), PRICE);
    }

    @Test
    @DisplayName("재투자 100% — 내부 원장 기준으로 재등록한다")
    void maxUsesLedger() {
        Strategy strategy = strategy(CycleRestartPolicy.REINVEST_ALL);
        StrategyCycle current = currentCycle(strategy.id(), new BigDecimal("1000.00"));
        stubLedger(strategy, current, "1200");

        service.rotate(strategy, current, ACCOUNT, USER, PRICE, null);

        verify(cycleSnapshotCreator).createCycleAndSnapshot(strategy.id(), STRATEGY_VERSION_ID, new BigDecimal("1200"), PRICE);
    }

    @Test
    @DisplayName("재투자 100% — 원장이 0 이하면 새 사이클 없이 PAUSED하고 관리자에게 알린다")
    void max_zeroLedger_pausesWithoutCreatingCycle() {
        Strategy strategy = strategy(CycleRestartPolicy.REINVEST_ALL);
        StrategyCycle current = currentCycle(strategy.id(), new BigDecimal("1000.00"));
        stubLedger(strategy, current, "0");

        service.rotate(strategy, current, ACCOUNT, USER, PRICE, null);

        verify(strategyStore).updateStatusUnlessArchived(strategy.id(), StrategyStatus.PAUSED);
        verify(cycleSnapshotCreator, never()).createCycleAndSnapshot(any(), any(), any(), any());
        verify(eventPublisher).publishEvent(new SeedShortageEvent(ACCOUNT.nickname(), StrategyTicker.SOXL, new BigDecimal("0"), false));
    }

    @Test
    @DisplayName("재투자 100% — 시드가 1주 가격 미만이면 새 사이클 없이 PAUSED하고 사용자에게 알린다")
    void rotate_pauses_when_seed_below_one_share() {
        Strategy strategy = strategy(CycleRestartPolicy.REINVEST_ALL);
        StrategyCycle current = currentCycle(strategy.id(), new BigDecimal("1000.00"));
        stubLedger(strategy, current, "50");

        service.rotate(strategy, current, ACCOUNT, USER, new BigDecimal("60"), null);

        verify(strategyStore).updateStatusUnlessArchived(strategy.id(), StrategyStatus.PAUSED);
        verifyNoInteractions(cycleSnapshotCreator);
        verify(eventPublisher).publishEvent(new SeedShortageEvent(ACCOUNT.nickname(), StrategyTicker.SOXL, new BigDecimal("50"), false));
        verify(eventPublisher).publishEvent(argThat((Object e) -> e instanceof StrategyAutoPausedEvent ev
                && ev.seed().compareTo(new BigDecimal("50")) == 0
                && ev.price().compareTo(new BigDecimal("60")) == 0
                && !ev.raisableByReinvest() // 원장 자체가 1주 미만 — 비율을 올려도 재개할 수 없다
                && ev.userId().equals(USER.userId())));
        verify(eventPublisher, never()).publishEvent(any(NewCycleStartedEvent.class));
        // 1주 미만 분기에서도 사이클 완료 알림은 PAUSE 알림보다 먼저 나간다
        InOrder order = inOrder(eventPublisher);
        order.verify(eventPublisher).publishEvent(any(CycleCompletedEvent.class));
        order.verify(eventPublisher).publishEvent(any(StrategyAutoPausedEvent.class));
    }

    @Test
    @DisplayName("NONE — 사이클 완료 알림 후 새 사이클 없이 PAUSED한다(원장 조회 없음)")
    void none_publishesCompletedAndPauses() {
        Strategy strategy = strategy(CycleRestartPolicy.STOP);
        StrategyCycle current = currentCycle(strategy.id(), new BigDecimal("1000.00"));

        service.rotate(strategy, current, ACCOUNT, USER, PRICE, null);

        verify(eventPublisher).publishEvent(argThat((Object e) -> e instanceof CycleCompletedEvent c && !c.manualCorrection())); // 배치 종료는 보정 안내를 붙이지 않는다
        verify(strategyStore).updateStatusUnlessArchived(strategy.id(), StrategyStatus.PAUSED);
        verifyNoInteractions(cyclePositionStore, cycleSnapshotCreator);
    }

    @Test
    @DisplayName("재투자 100% — 시드가 1주 가격과 같으면 재등록한다")
    void rotate_reopens_when_seed_equals_one_share_price() {
        Strategy strategy = strategy(CycleRestartPolicy.REINVEST_ALL);
        StrategyCycle current = currentCycle(strategy.id(), new BigDecimal("1000.00"));
        stubLedger(strategy, current, "60");

        service.rotate(strategy, current, ACCOUNT, USER, new BigDecimal("60"), null);

        verify(cycleSnapshotCreator).createCycleAndSnapshot(strategy.id(), STRATEGY_VERSION_ID, new BigDecimal("60"), new BigDecimal("60"));
        verify(strategyStore, never()).updateStatusUnlessArchived(any(), any());
    }

    @Test
    @DisplayName("재투자 100% — 가격이 null이면 양수 시드는 그대로 재등록한다")
    void rotate_with_null_price_keeps_positive_seed_rotation() {
        Strategy strategy = strategy(CycleRestartPolicy.REINVEST_ALL);
        StrategyCycle current = currentCycle(strategy.id(), new BigDecimal("1000.00"));
        stubLedger(strategy, current, "50");

        service.rotate(strategy, current, ACCOUNT, USER, null, null);

        verify(cycleSnapshotCreator).createCycleAndSnapshot(strategy.id(), STRATEGY_VERSION_ID, new BigDecimal("50"), null);
        verify(strategyStore, never()).updateStatusUnlessArchived(any(), any());
    }

    @Test
    @DisplayName("재투자 0% — 원장이 0 이하면 새 사이클 없이 PAUSED한다")
    void maintain_zeroLedger_pausesWithoutCreatingCycle() {
        Strategy strategy = strategy(TradingFixtures.REINVEST_NONE);
        StrategyCycle current = currentCycle(strategy.id(), new BigDecimal("1000.00"));
        stubLedger(strategy, current, "0");

        service.rotate(strategy, current, ACCOUNT, USER, PRICE, null);

        verify(strategyStore).updateStatusUnlessArchived(strategy.id(), StrategyStatus.PAUSED);
        verify(cycleSnapshotCreator, never()).createCycleAndSnapshot(any(), any(), any(), any());
    }

    @Test
    @DisplayName("재투자 100% — 재등록 도중 예외 발생 시 전략 PAUSED 후 재throw (좀비 사이클 방지)")
    void max_createCycleFails_pausesStrategyAndRethrows() {
        Strategy strategy = strategy(CycleRestartPolicy.REINVEST_ALL);
        StrategyCycle current = currentCycle(strategy.id(), new BigDecimal("1000.00"));
        RuntimeException boom = new RuntimeException("사이클 생성 실패");
        when(cycleSnapshotCreator.createCycleAndSnapshot(eq(strategy.id()), eq(STRATEGY_VERSION_ID), any(), eq(PRICE)))
                .thenThrow(boom);

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> service.rotate(strategy, current, ACCOUNT, USER, PRICE, null))
                .isSameAs(boom);

        verify(strategyStore).updateStatusUnlessArchived(strategy.id(), StrategyStatus.PAUSED);
        // 사용자에게 정지 사실을 알린다
        verify(eventPublisher).publishEvent(argThat((Object e) -> e instanceof CycleRotationFailedEvent ev
                && ev.userId().equals(USER.userId()) && ev.accountId().equals(ACCOUNT.id())
                && ev.ticker() == StrategyTicker.SOXL));
    }

    @Test
    @DisplayName("재등록 실패 알림 리스너가 던져도 원래 예외가 전파되고 알림 실패는 suppressed로 남는다")
    void rotationFailedNotifyFails_keepsOriginalException() {
        Strategy strategy = strategy(CycleRestartPolicy.REINVEST_ALL);
        StrategyCycle current = currentCycle(strategy.id(), new BigDecimal("1000.00"));
        RuntimeException boom = new RuntimeException("사이클 생성 실패");
        when(cycleSnapshotCreator.createCycleAndSnapshot(any(), any(), any(), any())).thenThrow(boom);
        RuntimeException notifyFailure = new RuntimeException("알림 실패");
        lenient().doThrow(notifyFailure).when(eventPublisher).publishEvent(any(CycleRotationFailedEvent.class));

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> service.rotate(strategy, current, ACCOUNT, USER, PRICE, null))
                .isSameAs(boom).hasSuppressedException(notifyFailure);

        verify(strategyStore).updateStatusUnlessArchived(strategy.id(), StrategyStatus.PAUSED);
    }

    @Test
    @DisplayName("PAUSE마저 실패하면 원래 예외에 suppressed로 남기고 재등록 실패 알림은 보내지 않는다")
    void pauseFails_keepsOriginalExceptionAndSkipsNotify() {
        Strategy strategy = strategy(CycleRestartPolicy.REINVEST_ALL);
        StrategyCycle current = currentCycle(strategy.id(), new BigDecimal("1000.00"));
        RuntimeException boom = new RuntimeException("사이클 생성 실패");
        when(cycleSnapshotCreator.createCycleAndSnapshot(any(), any(), any(), any())).thenThrow(boom);
        RuntimeException pauseFailure = new RuntimeException("DB 장애");
        doThrow(pauseFailure).when(strategyStore).updateStatusUnlessArchived(strategy.id(), StrategyStatus.PAUSED);

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> service.rotate(strategy, current, ACCOUNT, USER, PRICE, null))
                .isSameAs(boom).hasSuppressedException(pauseFailure);

        verify(eventPublisher, never()).publishEvent(any(CycleRotationFailedEvent.class));
    }

    @Test
    @DisplayName("재투자 0% — 원장은 1주 가격 이상인데 시드만 미만이면 비율을 올려 재개할 수 있다고 알린다")
    void rotate_belowOneShareByReinvestPercent_marksRaisable() {
        Strategy strategy = strategy(TradingFixtures.REINVEST_NONE);
        StrategyCycle current = currentCycle(strategy.id(), new BigDecimal("1000.00"));
        stubLedger(strategy, current, "1100"); // 원장 = 1주 가격 경계

        service.rotate(strategy, current, ACCOUNT, USER, new BigDecimal("1100"), null);

        verify(strategyStore).updateStatusUnlessArchived(strategy.id(), StrategyStatus.PAUSED);
        verify(eventPublisher).publishEvent(argThat((Object e) -> e instanceof StrategyAutoPausedEvent ev
                && ev.seed().compareTo(new BigDecimal("1000")) == 0 && ev.raisableByReinvest()));
    }

    @Test
    @DisplayName("가격을 모르고 원장이 0이면 비율을 올리라고 안내하지 않는다")
    void rotate_zeroLedgerWithoutPrice_isNotRaisable() {
        Strategy strategy = strategy(TradingFixtures.REINVEST_NONE);
        StrategyCycle current = currentCycle(strategy.id(), new BigDecimal("1000.00"));
        stubLedger(strategy, current, "0");

        service.rotate(strategy, current, ACCOUNT, USER, null, null);

        verify(eventPublisher).publishEvent(argThat((Object e) -> e instanceof StrategyAutoPausedEvent ev
                && ev.price() == null && !ev.raisableByReinvest()));
    }

    @Test
    @DisplayName("1주 미만으로 PAUSE한 뒤 알림 리스너가 던지면 재정지·재등록 실패 알림 없이 전파만 한다")
    void belowOneShare_listenerFails_doesNotRepauseOrNotifyRotationFailure() {
        Strategy strategy = strategy(CycleRestartPolicy.REINVEST_ALL);
        StrategyCycle current = currentCycle(strategy.id(), new BigDecimal("1000.00"));
        stubLedger(strategy, current, "50");
        lenient().doThrow(new RuntimeException("리스너 실패")).when(eventPublisher).publishEvent(any(StrategyAutoPausedEvent.class));

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> service.rotate(strategy, current, ACCOUNT, USER, new BigDecimal("60"), null))
                .hasMessage("리스너 실패");

        verify(strategyStore, times(1)).updateStatusUnlessArchived(strategy.id(), StrategyStatus.PAUSED);
        verify(eventPublisher, never()).publishEvent(any(CycleRotationFailedEvent.class));
    }

    @Test
    @DisplayName("재투자 100% — 사이클 생성 성공 뒤 알림 리스너가 예외를 던져도 전략은 PAUSED되지 않는다")
    void max_listenerFailsAfterCycleCreated_doesNotPause() {
        Strategy strategy = strategy(CycleRestartPolicy.REINVEST_ALL);
        StrategyCycle current = currentCycle(strategy.id(), new BigDecimal("1000.00"));
        lenient().doThrow(new RuntimeException("리스너 실패")).when(eventPublisher).publishEvent(any(NewCycleStartedEvent.class));

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> service.rotate(strategy, current, ACCOUNT, USER, PRICE, null))
                .hasMessage("리스너 실패");

        verify(cycleSnapshotCreator).createCycleAndSnapshot(eq(strategy.id()), eq(STRATEGY_VERSION_ID), any(), eq(PRICE));
        verify(strategyStore, never()).updateStatusUnlessArchived(any(), any());
    }

    @Test
    @DisplayName("완료 이벤트 리스너가 던지면 전략 PAUSED 후 재throw — 사이클 생성 없음 (좀비 방지)")
    void completedEventListenerFails_pausesAndRethrows() {
        Strategy strategy = strategy(CycleRestartPolicy.REINVEST_ALL);
        StrategyCycle current = currentCycle(strategy.id(), new BigDecimal("1000.00"));
        doThrow(new NoSuchElementException("프로필 없음")).when(eventPublisher).publishEvent(any(CycleCompletedEvent.class));

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> service.rotate(strategy, current, ACCOUNT, USER, PRICE, null))
                .isInstanceOf(NoSuchElementException.class);

        verify(strategyStore).updateStatusUnlessArchived(strategy.id(), StrategyStatus.PAUSED);
        verify(cycleSnapshotCreator, never()).createCycleAndSnapshot(any(), any(), any(), any());
        verify(eventPublisher).publishEvent(any(CycleRotationFailedEvent.class));
    }

    @Test
    @DisplayName("원장 조회가 던지면 전략 PAUSED 후 재throw")
    void ledgerReadFails_pausesAndRethrows() {
        Strategy strategy = strategy(CycleRestartPolicy.REINVEST_ALL);
        StrategyCycle current = currentCycle(strategy.id(), new BigDecimal("1000.00"));
        when(cyclePositionStore.findLatestOneByStrategyId(strategy.id())).thenThrow(new IllegalStateException("DB 장애"));

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> service.rotate(strategy, current, ACCOUNT, USER, PRICE, null))
                .isInstanceOf(IllegalStateException.class);

        verify(strategyStore).updateStatusUnlessArchived(strategy.id(), StrategyStatus.PAUSED);
        verify(cycleSnapshotCreator, never()).createCycleAndSnapshot(any(), any(), any(), any());
    }

    @Test
    @DisplayName("정상 rotation — CycleCompletedEvent가 NewCycleStartedEvent보다 먼저 발행된다")
    void completedEventPublishedBeforeNewCycleStarted() {
        Strategy strategy = strategy(CycleRestartPolicy.REINVEST_ALL);
        StrategyCycle current = currentCycle(strategy.id(), new BigDecimal("1000.00"));
        stubLedger(strategy, current, "1200");

        service.rotate(strategy, current, ACCOUNT, USER, PRICE, null);

        InOrder order = inOrder(eventPublisher);
        order.verify(eventPublisher).publishEvent(any(CycleCompletedEvent.class));
        order.verify(eventPublisher).publishEvent(any(NewCycleStartedEvent.class));
    }
}
