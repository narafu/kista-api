package com.kista.tradingcore.matching.domain.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

// VrRollover.decide — 운영 롤오버와 백테스트가 함께 쓰는 보류·V′·램프 판정
@DisplayName("VR 롤오버 판정")
class VrRolloverTest {

    // G=10 고정(램프 비활성), poolLimitRate 0.75 → 52주 뒤 26주마다 0.05 하강, 하한 0.50
    private static StrategyVrDetail detail(int recurringAmount) {
        return new StrategyVrDetail(UUID.randomUUID(), 2, new BigDecimal("15.00"), recurringAmount,
                10, 0, 0, 10, new BigDecimal("0.75"), 52, 26, new BigDecimal("0.50"));
    }

    @Test
    @DisplayName("진행: V′는 반영 전 예수금으로 계산하고, 반영 뒤 예수금·평가금·램프값을 돌려준다")
    void proceeds() {
        VrRollover result = VrRollover.decide(new BigDecimal("1000.00"), new BigDecimal("500.00"),
                new BigDecimal("10"), new BigDecimal("110.00"), 52, detail(100));

        assertThat(result).isInstanceOf(VrRollover.Proceed.class);
        VrRollover.Proceed proceed = (VrRollover.Proceed) result;
        BigDecimal expected = VrPosition.nextValue(new BigDecimal("1000.00"), new BigDecimal("500.00"), 10, 100,
                new BigDecimal("1100.00"));
        assertThat(proceed.newValue()).isEqualByComparingTo(expected);
        assertThat(proceed.adjustedDeposit()).isEqualByComparingTo("600.00");
        assertThat(proceed.evaluation()).isEqualByComparingTo("1100.00");
        assertThat(proceed.gradient()).isEqualTo(10);
        assertThat(proceed.poolLimitRate()).isEqualByComparingTo("0.70");
    }

    @Test
    @DisplayName("보류: 인출 반영 뒤 예수금이 음수면 V′를 계산하지 않는다")
    void holdsOnNegativeDeposit() {
        VrRollover result = VrRollover.decide(new BigDecimal("1000.00"), new BigDecimal("99.99"),
                new BigDecimal("10"), new BigDecimal("100.00"), 2, detail(-100));

        assertThat(result).isEqualTo(new VrRollover.Held(VrRolloverHoldReason.NEGATIVE_DEPOSIT, new BigDecimal("-0.01"), null));
    }

    @Test
    @DisplayName("경계: 인출로 예수금이 정확히 0이 되면 진행한다")
    void proceedsWhenWithdrawalLeavesZero() {
        VrRollover result = VrRollover.decide(new BigDecimal("1000.00"), new BigDecimal("100.00"),
                new BigDecimal("10"), new BigDecimal("100.00"), 2, detail(-100));

        assertThat(result).isInstanceOf(VrRollover.Proceed.class);
        assertThat(((VrRollover.Proceed) result).adjustedDeposit()).isEqualByComparingTo("0");
    }

    @Test
    @DisplayName("보류: V′ ≤ 0이면 계산한 V′와 함께 NON_POSITIVE_VALUE")
    void holdsOnNonPositiveValue() {
        // 보유 0·예수금 0·V=0 → 평가금 0, V′ = 0 + 0/G + 0 = 0
        VrRollover result = VrRollover.decide(BigDecimal.ZERO, new BigDecimal("0.00"),
                BigDecimal.ZERO, new BigDecimal("100.00"), 2, detail(0));

        assertThat(result).isInstanceOf(VrRollover.Held.class);
        VrRollover.Held held = (VrRollover.Held) result;
        assertThat(held.reason()).isEqualTo(VrRolloverHoldReason.NON_POSITIVE_VALUE);
        assertThat(held.newValue()).isEqualByComparingTo("0");
    }
}
