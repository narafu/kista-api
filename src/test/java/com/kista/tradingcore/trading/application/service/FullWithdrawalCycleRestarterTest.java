package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.support.TradingFixtures;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.application.event.CycleCompletedEvent;
import com.kista.tradingcore.trading.application.event.CycleRotationFailedEvent;
import com.kista.tradingcore.trading.application.event.StrategyCapitalChangedEvent;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import com.kista.tradingcore.trading.domain.model.CycleRestartPolicy;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

// 무한매수 전량 인출로 끝난 사이클 다음 처리 — 진행 중이면 재시작 정책(최신 종가, PRIVACY 기준표 없음), 정지면 종료만, 실패해도 인출 응답은 성공으로 두고 관리자 알림
@ExtendWith(MockitoExtension.class)
class FullWithdrawalCycleRestarterTest {

    @Mock StrategyStore strategyStore;
    @Mock StrategyCycleStore strategyCycleStore;
    @Mock CyclePositionStore cyclePositionStore;
    @Mock CycleRotationService cycleRotationService;
    @Mock ApplicationEventPublisher eventPublisher;

    FullWithdrawalCycleRestarter restarter;

    private final UUID strategyId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID accountId = UUID.randomUUID();
    private final TradingAccount account = TradingFixtures.tradingAccount(accountId, userId);
    private final StrategyCycle ended = aStrategyCycle().strategyId(strategyId).startAmount(new BigDecimal("800.00"))
            .endAmount(new BigDecimal("500.00")).endDate(LocalDate.of(2026, 1, 6)).build();
    private final CycleCompletedEvent completed = new CycleCompletedEvent(userId, accountId, "계좌",
            StrategyType.INFINITE, StrategyTicker.SOXL, CycleRestartPolicy.REINVEST_ALL, false);

    @BeforeEach
    void setUp() {
        restarter = new FullWithdrawalCycleRestarter(strategyStore, strategyCycleStore, cyclePositionStore,
                cycleRotationService, new TransactionTemplate(mock(PlatformTransactionManager.class)), eventPublisher);
    }

    private Strategy strategy(StrategyStatus status) {
        return aStrategy().id(strategyId).accountId(accountId).type(StrategyType.INFINITE).status(status).build();
    }

    // 인출 직전에 읽은 값과 잠금 뒤 다시 읽은 값이 같은 전략
    private Strategy givenStrategy(StrategyStatus status) {
        Strategy strategy = strategy(status);
        when(strategyStore.findById(strategyId)).thenReturn(Optional.of(strategy));
        return strategy;
    }

    @Test
    @DisplayName("진행 중 전략 — 끝난 사이클을 잠근 뒤 새 사이클을 열고, 완료 → 새 사이클 알림을 발행하지 않고 돌려준다")
    void active_opensNextAndReturnsEvents() {
        Strategy strategy = givenStrategy(StrategyStatus.ACTIVE);
        when(strategyCycleStore.requireLatestByStrategyId(strategyId)).thenReturn(ended);
        when(cyclePositionStore.findLatestOneByStrategyId(strategyId)).thenReturn(Optional.of(
                aCyclePosition().closingPrice(new BigDecimal("45.00")).build()));
        when(cycleRotationService.completedEvent(userId, strategy, account)).thenReturn(completed);
        when(cycleRotationService.openNext(userId, strategy, ended, account, new BigDecimal("45.00"), null)).thenReturn(List.of("새 사이클"));

        List<Object> events = restarter.restart(account, ended);

        assertThat(events).containsExactly(completed, "새 사이클");
        InOrder order = inOrder(strategyCycleStore, strategyStore, cycleRotationService);
        order.verify(strategyCycleStore).lockForUpdate(ended.id());
        order.verify(strategyStore).findById(strategyId); // 상태는 잠금 뒤에 읽는다
        order.verify(cycleRotationService).openNext(any(), any(), any(), any(), any(), any());
        verify(eventPublisher).publishEvent(new StrategyCapitalChangedEvent(userId)); // 캐시 무효화만 바로, 알림은 계좌 락 안에서 보내지 않는다
        verifyNoMoreInteractions(eventPublisher);
    }

    @Test
    @DisplayName("정지 전략 — 종료만 남기고 새 사이클을 열지 않는다(재개 때 연다)")
    void paused_leavesCycleEnded() {
        Strategy strategy = givenStrategy(StrategyStatus.PAUSED);

        assertThat(restarter.restart(account, ended)).isEmpty();

        verifyNoInteractions(cycleRotationService, eventPublisher);
        verify(strategyStore, never()).updateStatusUnlessArchived(any(), any());
    }

    @Test
    @DisplayName("재개가 먼저 새 사이클을 열었으면 물러난다 — 정상 전략을 정지하거나 알림을 보내지 않는다")
    void resumedFirst_doesNothing() {
        givenStrategy(StrategyStatus.ACTIVE);
        when(strategyCycleStore.requireLatestByStrategyId(strategyId)).thenReturn(aStrategyCycle().strategyId(strategyId).build());

        assertThat(restarter.restart(account, ended)).isEmpty();

        verifyNoInteractions(cycleRotationService, eventPublisher);
    }

    @Test
    @DisplayName("새 사이클 실패 — 예외를 밖으로 내지 않고(인출은 이미 반영) 정지한 뒤 완료·정지·관리자 알림을 돌려준다")
    void openFailure_pausesAndReports() {
        Strategy strategy = givenStrategy(StrategyStatus.ACTIVE);
        IllegalStateException boom = new IllegalStateException("DB 장애");
        CycleRotationFailedEvent failed = new CycleRotationFailedEvent(userId, accountId, "계좌", StrategyType.INFINITE, StrategyTicker.SOXL);
        when(strategyCycleStore.requireLatestByStrategyId(strategyId)).thenReturn(ended);
        when(cycleRotationService.completedEvent(userId, strategy, account)).thenReturn(completed);
        when(cycleRotationService.openNext(any(), any(), any(), any(), any(), any())).thenThrow(boom);
        when(cycleRotationService.pauseAfterFailure(userId, strategy, account, boom)).thenReturn(Optional.of(failed));

        List<Object> events = restarter.restart(account, ended);

        assertThat(events).hasSize(3).startsWith(completed, failed);
        assertThat(((TradingErrorEvent) events.getLast()).message()).contains(strategyId.toString()).contains("DB 장애");
    }

    @Test
    @DisplayName("DB 장애로 정지까지 실패해도 예외를 내지 않고 관리자에게만 알린다")
    void reloadAndPauseFailure_reportedNotThrown() {
        when(strategyStore.findById(strategyId)).thenThrow(new IllegalStateException("DB 장애"), new IllegalStateException("DB 장애 지속"));

        assertThat(restarter.restart(account, ended)).singleElement().isInstanceOf(TradingErrorEvent.class);

        verifyNoInteractions(cycleRotationService);
    }

    @Test
    @DisplayName("실패한 사이 재개가 새 사이클을 열었으면 정상 전략을 정지하지 않는다")
    void openFailure_resumedMeanwhile_doesNotPause() {
        givenStrategy(StrategyStatus.ACTIVE);
        when(strategyCycleStore.requireLatestByStrategyId(strategyId))
                .thenReturn(ended).thenReturn(aStrategyCycle().strategyId(strategyId).build());
        when(cycleRotationService.openNext(any(), any(), any(), any(), any(), any())).thenThrow(new IllegalStateException("DB 장애"));

        assertThat(restarter.restart(account, ended)).singleElement().isInstanceOf(TradingErrorEvent.class);

        verify(cycleRotationService, never()).pauseAfterFailure(any(), any(), any(), any());
    }

    @Test
    @DisplayName("알림 발송 — 하나가 실패해도 나머지를 보내고, 새 사이클 열기 실패로 알리지 않는다")
    void publish_continuesAfterFailure() {
        doThrow(new IllegalStateException("텔레그램 장애")).when(eventPublisher).publishEvent((Object) "첫째");

        assertThatCode(() -> restarter.publish(strategyId, List.of("첫째", "둘째"))).doesNotThrowAnyException();

        verify(eventPublisher).publishEvent((Object) "둘째");
        verifyNoMoreInteractions(eventPublisher);
    }
}
