package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.StrategyType;
import com.kista.shared.support.FixedClockTestConfig;
import com.kista.tradingcore.account.domain.model.Account;
import com.kista.tradingcore.support.TradingFixtures;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static com.kista.tradingcore.support.TradingFixtures.anOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

// 전량 인출 직전 체결 재확인 — 체결 0·모름으로 기록된 리포트 전 취소 주문만 다시 조회한다
@ExtendWith(MockitoExtension.class)
class FullWithdrawalFillRefresherTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 1, 6); // FixedClockTestConfig.FIXED의 KST 날짜

    @Mock StrategyCycleStore strategyCycleStore;
    @Mock CyclePositionStore cyclePositionStore;
    @Mock StrategyLedgerBudget ledgerBudget;
    @Mock CancelledOrderFillRecorder fillRecorder;

    FullWithdrawalFillRefresher refresher;

    private final UUID strategyId = UUID.randomUUID();
    private final Account account = TradingFixtures.stockAccount(UUID.randomUUID(), UUID.randomUUID());
    private final StrategyCycle cycle = aStrategyCycle().strategyId(strategyId).build();
    private final Order zero = cancelled(BigDecimal.ZERO);
    private final Order unknown = cancelled(null);

    @BeforeEach
    void setUp() {
        refresher = new FullWithdrawalFillRefresher(strategyCycleStore, cyclePositionStore, ledgerBudget, fillRecorder, FixedClockTestConfig.FIXED);
        lenient().when(strategyCycleStore.findLatestByStrategyId(strategyId)).thenReturn(Optional.of(cycle));
        lenient().when(cyclePositionStore.findLatestOne(cycle.id())).thenReturn(Optional.of(aCyclePosition().holdings(BigDecimal.TEN).build()));
        lenient().when(ledgerBudget.unreportedCancelledBuys(cycle, TODAY)).thenReturn(List.of(zero, cancelled(BigDecimal.TWO)));
        lenient().when(ledgerBudget.unreportedCancelledSells(cycle, TODAY)).thenReturn(List.of(unknown));
    }

    private static Order cancelled(BigDecimal filled) {
        return anOrder().id(UUID.randomUUID()).externalOrderId("E1").filledQuantity(filled).build();
    }

    private Strategy strategy(StrategyType type) {
        return aStrategy().id(strategyId).type(type).build();
    }

    @Test
    @DisplayName("무한매수 전량 인출 — 체결 0·모름인 매수·매도만 다시 조회하고, 확인된 체결분은 덮어쓰지 않는다")
    void fullWithdrawal_refreshesUnconfirmedOnly() {
        refresher.refresh(strategy(StrategyType.INFINITE), 10, account.toBrokerRef());

        verify(fillRecorder).record(List.of(zero, unknown), account.toBrokerRef());
    }

    @Test
    @DisplayName("일부 인출·예수금만 인출·다른 전략은 조회하지 않는다")
    void others_skip() {
        refresher.refresh(strategy(StrategyType.INFINITE), 9, account.toBrokerRef());
        refresher.refresh(strategy(StrategyType.INFINITE), 0, account.toBrokerRef());
        refresher.refresh(strategy(StrategyType.DCA), 10, account.toBrokerRef());

        verifyNoInteractions(fillRecorder);
    }
}
