package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Answers.CALLS_REAL_METHODS;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.withSettings;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;

// requireLatestByStrategyId 검증 — 조회 메서드만 stub하고 본문은 실제로 실행한다(CALLS_REAL_METHODS)
@Execution(ExecutionMode.SAME_THREAD)
class StrategyCycleStoreRequireLatestTest {

    private final StrategyCycleStore strategyCycleStore =
            mock(StrategyCycleStore.class, withSettings().defaultAnswer(CALLS_REAL_METHODS));

    // 활성 사이클 조회 시 참조할 전략 ID
    private static final UUID STRATEGY_ID = UUID.randomUUID();

    // 활성 사이클 존재 시 사용할 샘플 사이클
    private static final StrategyCycle CYCLE = aStrategyCycle()
            .strategyId(STRATEGY_ID)
            .strategyVersionId(UUID.randomUUID())
            .startAmount(BigDecimal.valueOf(1000))
            .startDate(LocalDate.of(2026, 7, 1))
            .build();

    @Test
    @DisplayName("활성 사이클이 존재하면 해당 사이클을 반환한다")
    void returnsCycleWhenPresent() {
        doReturn(Optional.of(CYCLE)).when(strategyCycleStore).findLatestByStrategyId(STRATEGY_ID);

        StrategyCycle result = strategyCycleStore.requireLatestByStrategyId(STRATEGY_ID);

        assertThat(result).isEqualTo(CYCLE);
    }

    @Test
    @DisplayName("활성 사이클이 없으면 strategyId를 포함한 NoSuchElementException을 던진다")
    void throwsWhenAbsent() {
        doReturn(Optional.empty()).when(strategyCycleStore).findLatestByStrategyId(STRATEGY_ID);

        assertThatThrownBy(() -> strategyCycleStore.requireLatestByStrategyId(STRATEGY_ID))
                .isInstanceOf(java.util.NoSuchElementException.class)
                .hasMessageContaining("활성 사이클 없음")
                .hasMessageContaining(STRATEGY_ID.toString());
    }
}
