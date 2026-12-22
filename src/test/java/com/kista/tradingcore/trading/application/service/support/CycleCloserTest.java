package com.kista.tradingcore.trading.application.service.support;

import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.application.port.output.StrategyCyclePort;
import com.kista.tradingcore.trading.application.port.output.StrategyPort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;

@ExtendWith(MockitoExtension.class)
@DisplayName("CycleCloser 단위 테스트")
class CycleCloserTest {

    @Mock
    private StrategyCyclePort strategyCyclePort;
    @Mock
    private StrategyPort strategyPort;

    private final UUID strategyId = UUID.randomUUID();
    private final UUID cycleId = UUID.randomUUID();

    private Strategy activeStrategy() {
        return aStrategy().id(strategyId).build();
    }

    private StrategyCycle currentCycle() {
        return aStrategyCycle()
                .id(cycleId)
                .strategyId(strategyId)
                .strategyVersionId(UUID.randomUUID())
                .startAmount(BigDecimal.valueOf(1000))
                .startDate(LocalDate.now())
                .build();
    }

    @Test
    @DisplayName("holdings==0이면 사이클을 종료하고 전략을 PAUSED로 저장한다")
    void closeIfExhausted_holdingsZero_endsCycle() {
        Strategy strategy = activeStrategy();
        StrategyCycle cycle = currentCycle();
        AccountBalance balance = new AccountBalance(0, null, BigDecimal.valueOf(500));
        LocalDate tradeDate = LocalDate.of(2026, 7, 17);
        Strategy pausedStrategy = strategy.withStatus(StrategyStatus.PAUSED);

        CycleCloser.CycleEndResult result = CycleCloser.closeIfExhausted(
                strategyCyclePort, strategyPort, strategy, cycle, balance, tradeDate);

        // 사이클 종료 기록 — 종료금액=deposit, 종료일자=tradeDate
        verify(strategyCyclePort).markEnded(cycle.id(), balance.deposit(), tradeDate);
        // 조건부 pause — 전체 save는 동시 보관(ARCHIVED)을 덮어쓸 수 있다
        verify(strategyPort).updateStatusUnlessArchived(strategyId, StrategyStatus.PAUSED);
        verify(strategyPort, never()).save(any());
        assertThat(result.strategy()).isEqualTo(pausedStrategy);
        assertThat(result.ended()).isTrue();
        assertThat(result.endDate()).isEqualTo(tradeDate);
    }

    @Test
    @DisplayName("holdings>0이면 포트를 호출하지 않고 원본 전략을 그대로 반환한다")
    void closeIfExhausted_holdingsPositive_noOp() {
        Strategy strategy = activeStrategy();
        StrategyCycle cycle = currentCycle();
        AccountBalance balance = new AccountBalance(5, BigDecimal.TEN, BigDecimal.valueOf(500));
        LocalDate tradeDate = LocalDate.of(2026, 7, 17);

        CycleCloser.CycleEndResult result = CycleCloser.closeIfExhausted(
                strategyCyclePort, strategyPort, strategy, cycle, balance, tradeDate);

        verifyNoInteractions(strategyCyclePort, strategyPort);
        assertThat(result.strategy()).isEqualTo(strategy);
        assertThat(result.ended()).isFalse();
        assertThat(result.endDate()).isNull();
    }

    @Test
    @DisplayName("holdings 0.00000000도 종료 대상이다")
    void closeIfExhausted_scaledZeroHoldings_endsCycle() {
        Strategy strategy = activeStrategy();
        StrategyCycle cycle = currentCycle();
        AccountBalance balance = new AccountBalance(new BigDecimal("0.00000000"), null, BigDecimal.valueOf(500));
        LocalDate tradeDate = LocalDate.of(2026, 7, 17);

        CycleCloser.CycleEndResult result = CycleCloser.closeIfExhausted(
                strategyCyclePort, strategyPort, strategy, cycle, balance, tradeDate);

        assertThat(result.ended()).isTrue();
        verify(strategyCyclePort).markEnded(cycle.id(), balance.deposit(), tradeDate);
    }
}
