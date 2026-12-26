package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.support.TradingFixtures;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import org.springframework.context.ApplicationEventPublisher;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import com.kista.tradingcore.trading.domain.model.TradingUserProfile;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

// 무한매수 전량 인출로 끝난 사이클 다음 처리 — 진행 중이면 rotate(최신 종가, PRIVACY 기준표 없음), 정지면 종료만, 실패해도 인출 응답은 성공으로 두고 관리자 알림
@ExtendWith(MockitoExtension.class)
class FullWithdrawalCycleRestarterTest {

    @Mock StrategyStore strategyStore;
    @Mock CyclePositionStore cyclePositionStore;
    @Mock TradingUserProfilePort tradingUserProfilePort;
    @Mock CycleRotationService cycleRotationService;
    @Mock ApplicationEventPublisher eventPublisher;

    FullWithdrawalCycleRestarter restarter;

    private final UUID strategyId = UUID.randomUUID();
    private final UUID userId = UUID.randomUUID();
    private final UUID accountId = UUID.randomUUID();
    private final TradingAccount account = TradingFixtures.tradingAccount(accountId, userId);
    private final StrategyCycle ended = aStrategyCycle().strategyId(strategyId).startAmount(new BigDecimal("800.00"))
            .endAmount(new BigDecimal("500.00")).endDate(LocalDate.of(2026, 1, 6)).build();

    @BeforeEach
    void setUp() {
        restarter = new FullWithdrawalCycleRestarter(strategyStore, cyclePositionStore, tradingUserProfilePort,
                cycleRotationService, eventPublisher);
    }

    private Strategy givenStrategy(StrategyStatus status) {
        Strategy strategy = aStrategy().id(strategyId).accountId(accountId).type(StrategyType.INFINITE).status(status).build();
        when(strategyStore.findByIdOrThrow(strategyId)).thenReturn(strategy);
        return strategy;
    }

    @Test
    @DisplayName("진행 중 전략 — 끝난 사이클로 rotate(가격 = 최신 포지션 종가, 기준표 없음)를 부른다")
    void active_rotatesWithLatestClosingPrice() {
        Strategy strategy = givenStrategy(StrategyStatus.ACTIVE);
        TradingUserProfile profile = TradingFixtures.tradingUserProfile(userId);
        when(tradingUserProfilePort.findByUserId(userId)).thenReturn(Optional.of(profile));
        when(cyclePositionStore.findLatestOneByStrategyId(strategyId)).thenReturn(Optional.of(
                aCyclePosition().closingPrice(new BigDecimal("45.00")).build()));

        restarter.restart(account, ended);

        verify(cycleRotationService).rotate(eq(strategy), eq(ended), eq(account), eq(profile),
                eq(new BigDecimal("45.00")), isNull());
        verifyNoInteractions(eventPublisher);
    }

    @Test
    @DisplayName("정지 전략 — 종료만 남기고 rotate하지 않는다(재개 때 새 사이클)")
    void paused_leavesCycleEnded() {
        givenStrategy(StrategyStatus.PAUSED);

        restarter.restart(account, ended);

        verifyNoInteractions(cycleRotationService, tradingUserProfilePort, eventPublisher);
        verify(strategyStore, never()).updateStatusUnlessArchived(any(), any());
    }

    @Test
    @DisplayName("rotate 실패 — 예외를 밖으로 내지 않고(인출은 이미 반영) 관리자에게 알린다. PAUSED·사용자 알림은 rotate가 맡는다")
    void rotationFailure_reportedNotThrown() {
        Strategy strategy = givenStrategy(StrategyStatus.ACTIVE);
        when(tradingUserProfilePort.findByUserId(userId)).thenReturn(Optional.of(TradingFixtures.tradingUserProfile(userId)));
        doThrow(new IllegalStateException("DB 장애")).when(cycleRotationService)
                .rotate(eq(strategy), eq(ended), any(), any(), any(), any());

        assertThatCode(() -> restarter.restart(account, ended)).doesNotThrowAnyException();

        ArgumentCaptor<TradingErrorEvent> reported = ArgumentCaptor.forClass(TradingErrorEvent.class);
        verify(eventPublisher).publishEvent(reported.capture());
        assertThat(reported.getValue().message()).contains(strategyId.toString()).contains("DB 장애");
        verify(strategyStore, never()).updateStatusUnlessArchived(any(), any());
    }

    @Test
    @DisplayName("사용자 정보 없음 — rotate 없이 정지해 끝난 사이클만 남은 진행 중 전략(좀비)을 만들지 않고 관리자에게 알린다")
    void missingProfile_pausesAndReports() {
        givenStrategy(StrategyStatus.ACTIVE);
        when(tradingUserProfilePort.findByUserId(userId)).thenReturn(Optional.empty());

        assertThatCode(() -> restarter.restart(account, ended)).doesNotThrowAnyException();

        verify(strategyStore).updateStatusUnlessArchived(strategyId, StrategyStatus.PAUSED);
        verifyNoInteractions(cycleRotationService);
        verify(eventPublisher).publishEvent(any(TradingErrorEvent.class));
    }
}
