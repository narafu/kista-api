package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StrategyTest {

    @Test
    void requireNotArchived_throws_for_archived() {
        assertThatThrownBy(() -> strategy(StrategyStatus.ARCHIVED).requireNotArchived())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("종료된 전략은 변경할 수 없습니다.");
        assertThatCode(() -> strategy(StrategyStatus.ACTIVE).requireNotArchived()).doesNotThrowAnyException();
        assertThatCode(() -> strategy(StrategyStatus.PAUSED).requireNotArchived()).doesNotThrowAnyException();
        assertThat(strategy(StrategyStatus.ARCHIVED).isArchived()).isTrue();
    }

    @Test
    void archived_labels_use_terminate_wording() {
        assertThat(StrategyStatus.ARCHIVED.getLabel()).isEqualTo("종료됨(기록 보관)");
        assertThat(StrategyAction.ARCHIVE.getLabel()).isEqualTo("종료");
        assertThat(StrategyAction.BlockReason.ARCHIVED.getLabel()).isEqualTo("종료된 전략");
    }

    private static Strategy strategy(StrategyStatus status) {
        return new Strategy(UUID.randomUUID(), UUID.randomUUID(), StrategyType.INFINITE, status,
                StrategyTicker.SOXL, StrategyCycleSeedType.NONE);
    }
}
