package com.kista.tradingcore.trading.adapter.in.schedule;

import com.kista.tradingcore.account.domain.model.Account;
import com.kista.tradingcore.trading.domain.model.BatchContext;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.TradingUserProfile;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.application.port.output.TradingErrorReportPort;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.support.TradingFixtures;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;
import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;

@ExtendWith(MockitoExtension.class)
class BatchContextFactoryTest {

    @Mock AccountPort accountPort;
    @Mock StrategyCycleStore strategyCycleStore;
    @Mock TradingUserProfilePort tradingUserProfilePort;
    @Mock TradingErrorReportPort errorReportPort;
    @InjectMocks BatchContextFactory factory;

    private static final UUID USER_ID    = UUID.randomUUID();
    private static final UUID ACCOUNT_ID = UUID.randomUUID();

    private Strategy mockStrategy(UUID accountId) {
        return aStrategy().accountId(accountId).build();
    }

    private StrategyCycle mockCycle(UUID strategyId) {
        return aStrategyCycle()
                .strategyId(strategyId)
                .startAmount(new BigDecimal("1000.00"))
                .startDate(LocalDate.now())
                .createdAt(Instant.now())
                .build();
    }

    private StrategyCycle mockEndedCycle(UUID strategyId) {
        // mockCycle과 동일 패턴 + endAmount/endDate 채움 — 종료된 사이클
        return aStrategyCycle()
                .strategyId(strategyId)
                .startAmount(new BigDecimal("1000.00"))
                .endAmount(new BigDecimal("1100.00"))
                .startDate(LocalDate.now().minusDays(7))
                .endDate(LocalDate.now().minusDays(1))
                .createdAt(Instant.now())
                .build();
    }

    private Account mockAccount(UUID accountId) {
        return TradingFixtures.stockAccount(accountId, USER_ID);
    }

    private TradingUserProfile mockUserProfile() {
        return TradingFixtures.tradingUserProfile(USER_ID);
    }

    @Test
    void buildAll_returnsContextsForAllStrategies() {
        Strategy strategy = mockStrategy(ACCOUNT_ID);
        StrategyCycle cycle = mockCycle(strategy.id());
        Account account = mockAccount(ACCOUNT_ID);
        TradingUserProfile userProfile = mockUserProfile();

        when(strategyCycleStore.findLatestByStrategyIds(List.of(strategy.id())))
                .thenReturn(Map.of(strategy.id(), cycle));
        when(accountPort.findAll()).thenReturn(List.of(account));
        when(tradingUserProfilePort.findAllByUserIds(List.of(USER_ID))).thenReturn(Map.of(USER_ID, userProfile));

        List<BatchContext> result = factory.buildAll(List.of(strategy));

        assertThat(result).containsExactly(new BatchContext(strategy, cycle, TradingAccount.from(account), userProfile));
    }

    @Test
    void buildAll_emptyStrategies_returnsEmptyList() {
        when(accountPort.findAll()).thenReturn(List.of());
        when(tradingUserProfilePort.findAllByUserIds(List.of())).thenReturn(Map.of());
        when(strategyCycleStore.findLatestByStrategyIds(List.of())).thenReturn(Map.of());

        List<BatchContext> result = factory.buildAll(List.of());
        assertThat(result).isEmpty();
    }

    @Test
    void buildAll_contextBuildFails_skipsFailedStrategyAndNotifiesAdmin() {
        // strategy1 계좌를 배치 조회 결과에서 찾을 수 없음 → skip + notifyError, strategy2는 포함
        Strategy strategy1 = mockStrategy(ACCOUNT_ID);
        UUID accountId2 = UUID.randomUUID();
        Strategy strategy2 = mockStrategy(accountId2);
        StrategyCycle cycle2 = mockCycle(strategy2.id());
        Account account2 = mockAccount(accountId2);
        TradingUserProfile userProfile = mockUserProfile();

        when(strategyCycleStore.findLatestByStrategyIds(List.of(strategy1.id(), strategy2.id())))
                .thenReturn(Map.of(strategy1.id(), mockCycle(strategy1.id()), strategy2.id(), cycle2));
        // account2만 배치 조회 결과에 포함 — strategy1의 ACCOUNT_ID는 조회되지 않아 NoSuchElementException 발생
        when(accountPort.findAll()).thenReturn(List.of(account2));
        when(tradingUserProfilePort.findAllByUserIds(List.of(USER_ID))).thenReturn(Map.of(USER_ID, userProfile));

        List<BatchContext> result = factory.buildAll(List.of(strategy1, strategy2));

        verify(errorReportPort).reportError(argThat(e -> e instanceof NoSuchElementException));
        assertThat(result).hasSize(1);
        assertThat(result.getFirst().strategy()).isEqualTo(strategy2);
    }

    @Test
    void buildAll_latestCycleAlreadyEnded_skipsAndNotifiesAdmin() {
        // rotation 실패로 새 사이클이 없는 좀비 상태 — 종료 사이클에 주문이 나가면 안 됨
        Strategy strategy = mockStrategy(ACCOUNT_ID);
        when(strategyCycleStore.findLatestByStrategyIds(List.of(strategy.id())))
                .thenReturn(Map.of(strategy.id(), mockEndedCycle(strategy.id())));
        when(accountPort.findAll()).thenReturn(List.of());
        when(tradingUserProfilePort.findAllByUserIds(List.of())).thenReturn(Map.of());

        List<BatchContext> result = factory.buildAll(List.of(strategy));

        assertThat(result).isEmpty();
        verify(errorReportPort).reportError(argThat(e -> e instanceof IllegalStateException));
    }
}
