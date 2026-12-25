package com.kista.tradingcore.trading.domain.creation;

import com.kista.tradingcore.trading.domain.model.FieldRejectedException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// VR 램프·인출식 최소자산 규칙 — 등록·재설정·백테스트·인출이 공유한다
@DisplayName("VrRampValidator 단위 테스트")
class VrRampValidatorTest {

    // 열: 주기, 밴드, gradient 초기값·유예·단계·상한, 한도율 초기값·유예·단계·하한
    @ParameterizedTest(name = "[{index}] {10}: {11}")
    @DisplayName("램프 위반은 어긴 필드에 귀속해 거절한다")
    @CsvSource(nullValues = "-", value = {
            "0,  15, 10, 52, 52, 20, 0.75, 52, 26, 0.5,  intervalWeeks,        VR 전략의 리밸런싱 주기는 1주 이상이어야 합니다.",
            "-1, 15, 10, 52, 52, 20, 0.75, 52, 26, 0.5,  intervalWeeks,        VR 전략의 리밸런싱 주기는 1주 이상이어야 합니다.",
            "4,  -,  10, 52, 52, 20, 0.75, 52, 26, 0.5,  bandWidth,            VR 전략의 밴드 폭은 0보다 커야 합니다.",
            "4,  0,  10, 52, 52, 20, 0.75, 52, 26, 0.5,  bandWidth,            VR 전략의 밴드 폭은 0보다 커야 합니다.",
            "4,  15, 0,  52, 52, 20, 0.75, 52, 26, 0.5,  initialGradient,      VR 전략의 초기 gradient는 0보다 커야 합니다.",
            "4,  15, 10, 52, -1, 20, 0.75, 52, 26, 0.5,  gStepWeeks,           VR 전략의 gradient 단계주기는 0 이상이어야 합니다.",
            "4,  15, 10, -1, 52, 20, 0.75, 52, 26, 0.5,  gGraceWeeks,          VR 전략의 gradient 유예 주수는 0 이상이어야 합니다.",
            "4,  15, 15, 52, 52, 14, 0.75, 52, 26, 0.5,  gMax,                 VR 전략의 gradient 상한은 초기 gradient 이상이어야 합니다.",
            "4,  15, 10, 52, 52, 20, 0.75, 52, -1, 0.5,  pStepWeeks,           VR 전략의 pool 한도율 단계주기는 0 이상이어야 합니다.",
            "4,  15, 10, 52, 52, 20, 0.75, -1, 26, 0.5,  pGraceWeeks,          VR 전략의 pool 한도율 유예 주수는 0 이상이어야 합니다.",
            "4,  15, 10, 52, 52, 20, 1.01, 52, 26, 0.5,  initialPoolLimitRate, VR 전략의 초기 pool 한도율은 1 이하여야 합니다.",
            "4,  15, 10, 52, 52, 20, 0.50, 52, 26, 0.51, poolLimitFloor,       VR 전략의 pool 한도율 하한은 0 이상 초기 pool 한도율 이하여야 합니다.",
            "4,  15, 10, 52, 52, 20, 0.75, 52, 26, -0.1, poolLimitFloor,       VR 전략의 pool 한도율 하한은 0 이상 초기 pool 한도율 이하여야 합니다.",
            // 한도율 램프를 꺼도 하한 > 초기값은 DB CHECK 위반이라 거절한다
            "4,  15, 10, 52, 52, 20, 0.60, 0,  0,  0.90, poolLimitFloor,       VR 전략의 pool 한도율 하한은 0 이상 초기 pool 한도율 이하여야 합니다.",
            "4,  15, 10, 52, 52, 20, 0.75, 52, 26, 0,    poolLimitFloor,       VR 전략의 pool 한도율 램프를 쓰려면 pool 한도율 하한이 0보다 커야 합니다."
    })
    void validateRampParams_rejects(int intervalWeeks, BigDecimal bandWidth, int g, int gGrace, int gStep, int gMax,
                                    BigDecimal rate, int pGrace, int pStep, BigDecimal floor, String field, String message) {
        VrRampParams ramp = new VrRampParams(g, gGrace, gStep, gMax, rate, pGrace, pStep, floor);

        assertThatThrownBy(() -> VrRampValidator.validateRampParams(intervalWeeks, bandWidth, ramp))
                .isInstanceOfSatisfying(FieldRejectedException.class, e -> assertThat(e.field()).isEqualTo(field))
                .hasMessage(message);
    }

    @ParameterizedTest(name = "[{index}] {8}")
    @DisplayName("램프 경계값과 비활성 램프(단계주기 0)의 미사용 값은 통과한다")
    @CsvSource({
            "10, 52, 52, 20, 0.75, 52, 26, 0.5,  기본값",
            "10, 0,  1,  10, 1,    0,  1,  1,    상한=초기값·한도율 1·하한=초기값",
            "10, 0,  0,  0,  0.75, 52, 26, 0.5,  gStepWeeks=0이면 gMax 0 허용",
            "10, 52, 52, 20, 0.60, 0,  0,  0,    pStepWeeks=0이면 하한 0 허용"
    })
    void validateRampParams_accepts(int g, int gGrace, int gStep, int gMax, BigDecimal rate, int pGrace, int pStep,
                                    BigDecimal floor, String description) {
        VrRampParams ramp = new VrRampParams(g, gGrace, gStep, gMax, rate, pGrace, pStep, floor);

        assertThatCode(() -> VrRampValidator.validateRampParams(1, new BigDecimal("0.01"), ramp)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("리밸런싱 주기는 생략(null)도 거절한다")
    void requireIntervalWeeks_rejectsNull() {
        assertThatThrownBy(() -> VrRampValidator.requireIntervalWeeks(null)).isInstanceOf(FieldRejectedException.class);
    }

    @ParameterizedTest(name = "[{index}] 적립액 {0}, 게이트 자산 {1}, 비교 자산 {2}")
    @DisplayName("거치·인출식은 게이트 자산이 0보다 커야 하고, 인출식은 비교 자산이 필요 자산 이상이어야 한다")
    @CsvSource(nullValues = "-", value = {
            "0,    0,      0,        VR 거치식/인출식은 초기 V값과 초기 예수금 중 하나는 0보다 커야 합니다.",
            "-100, 0,      0,        VR 거치식/인출식은 초기 V값과 초기 예수금 중 하나는 0보다 커야 합니다.",
            "-100, 100100, 100,      인출식 VR 전략의 초기 자산은 20000.00 이상이어야 합니다.",
            "-100, 20000,  19999.99, 인출식 VR 전략의 초기 자산은 20000.00 이상이어야 합니다.",
            "-100, 20000,  20000,    -",
            "0,    0.01,   0,        -",
            "200,  0,      0,        -"
    })
    void validateWithdrawalSufficiency(int recurringAmount, BigDecimal gateAssets, BigDecimal requiredCheckAssets, String message) {
        var result = assertThatCode(() -> VrRampValidator.validateWithdrawalSufficiency(recurringAmount, 2, gateAssets, requiredCheckAssets));

        if (message == null) result.doesNotThrowAnyException();
        else result.isInstanceOf(IllegalArgumentException.class).hasMessage(message);
    }

    @ParameterizedTest(name = "인출액 {0}, {1}주 주기 → {2}")
    @DisplayName("인출식 필요 자산 = |인출액| × 400 / 주기, 센트 반올림")
    @CsvSource({"-100, 4, 10000.00", "-100, 2, 20000.00", "-100, 3, 13333.33", "-200, 3, 26666.67"})
    void requiredWithdrawalAssets(int recurringAmount, int intervalWeeks, BigDecimal expected) {
        assertThat(VrRampValidator.requiredWithdrawalAssets(recurringAmount, intervalWeeks)).isEqualTo(expected);
    }
}
