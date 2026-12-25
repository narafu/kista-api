package com.kista.tradingcore.matching.domain.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;

// 중간부터 시작 입력 검증 — 주식 정수 주 경로
class BootstrapPositionTest {

    @Test
    void 주식_정수_보유는_그대로_통과한다() {
        assertThat(BootstrapPosition.validate(new BigDecimal("10"), new BigDecimal("40"))).isEqualByComparingTo("10");
    }

    @Test
    void 주식_소수_보유는_거부한다() {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> BootstrapPosition.validate(new BigDecimal("0.5"), new BigDecimal("40")))
                .withMessage("주식 보유 수량은 정수여야 합니다.");
    }

    @Test
    void 주식_보유가_int_범위를_넘으면_거부한다() {
        BigDecimal overMax = BigDecimal.valueOf(Integer.MAX_VALUE).add(BigDecimal.ONE);
        assertThatIllegalArgumentException()
                .isThrownBy(() -> BootstrapPosition.validate(overMax, new BigDecimal("40")))
                .withMessage("주식 보유 수량이 허용 범위를 넘었습니다.");
    }

    // 수량·평단가 조합 규칙 — "-"는 미입력(null)
    @ParameterizedTest(name = "보유 {0}, 평단 {1} → {2}")
    @CsvSource(nullValues = "-", value = {
            "10, -,  보유 수량이 있으면 평단가는 0보다 커야 합니다.",
            "10, 0,  보유 수량이 있으면 평단가는 0보다 커야 합니다.",
            "-1, -,  보유 수량은 0 이상이어야 합니다.",
            "-,  -5, 평단가는 0 이상이어야 합니다."
    })
    void 수량과_평단가_조합_위반은_거부한다(BigDecimal holdings, BigDecimal avgPrice, String message) {
        assertThatIllegalArgumentException()
                .isThrownBy(() -> BootstrapPosition.validate(holdings, avgPrice))
                .withMessage(message);
    }

    @ParameterizedTest(name = "보유 {0} → 0주")
    @CsvSource(nullValues = "-", value = {"-", "0"})
    void 보유가_없으면_빈_포지션이다(BigDecimal holdings) {
        assertThat(BootstrapPosition.validate(holdings, null)).isZero();
    }
}
