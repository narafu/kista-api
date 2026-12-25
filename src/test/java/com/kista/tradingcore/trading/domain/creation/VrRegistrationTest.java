package com.kista.tradingcore.trading.domain.creation;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.trading.domain.model.RegisterStrategyCommand;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.math.BigDecimal;

import static com.kista.tradingcore.support.StrategyCommands.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class VrRegistrationTest {

    private static final BigDecimal EVALUATED = new BigDecimal("3000");

    // 테스트용 VR 명령 — 예수금·주기·적립액·V값만 바꿔 가며 쓴다
    private static RegisterStrategyCommand cmd(BigDecimal deposit, Integer recurring, BigDecimal vrValue, VrRampInput ramp) {
        return vr().ticker(StrategyTicker.TQQQ).deposit(deposit).intervalWeeks(4).bandWidth("15").recurringAmount(recurring).vrRamp(ramp).vrValue(vrValue).build();
    }

    private static ResolvedCreation resolved(Integer intervalWeeks, Integer recurring) {
        return new ResolvedCreation(StrategyTicker.TQQQ, 0, intervalWeeks, new BigDecimal("15"), recurring);
    }

    @Test
    void resolve_explicitVrValueOverridesEvaluated() {
        var cmd = cmd(BigDecimal.ZERO, 0, new BigDecimal("5000"), VrRampInput.NONE);
        assertThat(VrRegistration.resolve(cmd, resolved(4, 0), BigDecimal.ZERO, EVALUATED).vrValue()).isEqualByComparingTo("5000");
    }

    @Test
    void resolve_zeroVrValueFallsBackToEvaluated() {
        var cmd = cmd(BigDecimal.ZERO, 0, BigDecimal.ZERO, VrRampInput.NONE);
        assertThat(VrRegistration.resolve(cmd, resolved(4, 0), BigDecimal.ZERO, EVALUATED).vrValue()).isEqualByComparingTo("3000");
    }

    @Test
    void resolve_negativeVrValue_throws() {
        var cmd = cmd(BigDecimal.ZERO, 0, new BigDecimal("-1"), VrRampInput.NONE);
        assertThatThrownBy(() -> VrRegistration.resolve(cmd, resolved(4, 0), BigDecimal.ZERO, EVALUATED))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("VR 전략의 초기 V값은 0 이상이어야 합니다.");
    }

    @Test
    void resolve_withdrawalUsesEvaluatedNotOverride() {
        var cmd = cmd(BigDecimal.ZERO, -100, new BigDecimal("1000000"), VrRampInput.NONE);
        assertThatThrownBy(() -> VrRegistration.resolve(cmd, resolved(4, -100), BigDecimal.ZERO, BigDecimal.ZERO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("인출식 VR 전략의 초기 자산은 10000.00 이상이어야 합니다.");
    }

    @Test
    void resolve_intervalWeeksCheckedFirst() {
        // 램프 무효(gradient 음수)와 intervalWeeks=0 동시 — intervalWeeks 문구가 먼저
        var badRamp = new VrRampInput(-1, null, null, null, null, null, null, null);
        var cmd = cmd(BigDecimal.ZERO, 0, null, badRamp);
        assertThatThrownBy(() -> VrRegistration.resolve(cmd, resolved(0, 0), BigDecimal.ZERO, EVALUATED))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("VR 전략의 리밸런싱 주기는 1주 이상이어야 합니다.");
    }

    // 초기 자산 게이트 — 적립식만 V·예수금이 모두 0이어도 된다(V는 평가금 0으로 해석)
    @Test
    void resolve_depositPlanAllowsZeroAssets() {
        var registration = VrRegistration.resolve(cmd(null, 200, null, VrRampInput.NONE), resolved(4, 200), BigDecimal.ZERO, BigDecimal.ZERO);
        assertThat(registration.vrValue()).isZero();
        assertThat(registration.ramp()).isEqualTo(VrRampInput.NONE.withDefaults(200));
    }

    @ParameterizedTest(name = "적립액 {0}")
    @ValueSource(ints = {0, -100})
    void resolve_nonDepositPlanRequiresAssets(int recurring) {
        var cmd = cmd(BigDecimal.ZERO, recurring, null, VrRampInput.NONE);
        assertThatThrownBy(() -> VrRegistration.resolve(cmd, resolved(4, recurring), BigDecimal.ZERO, BigDecimal.ZERO))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("VR 거치식/인출식은 초기 V값과 초기 예수금 중 하나는 0보다 커야 합니다.");
    }

    // 인출식 최소자산은 평가금 + 예수금으로 본다 — 합이 정확히 필요 자산이면 통과, 1센트라도 모자라면 거절
    @Test
    void resolve_withdrawalCountsDepositTowardRequiredAssets() {
        var cmd = cmd(null, -100, null, VrRampInput.NONE);
        assertThat(VrRegistration.resolve(cmd, resolved(4, -100), new BigDecimal("7000"), EVALUATED).vrValue()).isEqualByComparingTo("3000");
        assertThatThrownBy(() -> VrRegistration.resolve(cmd, resolved(4, -100), new BigDecimal("6999.99"), EVALUATED))
                .hasMessage("인출식 VR 전략의 초기 자산은 10000.00 이상이어야 합니다.");
    }

    @Test
    void resolve_explicitRampKeptAndValidated() {
        var ramp = new VrRampInput(12, 10, 5, 18, new BigDecimal("0.60"), 8, 4, new BigDecimal("0.30"));
        assertThat(VrRegistration.resolve(cmd(null, 0, null, ramp), resolved(4, 0), BigDecimal.ZERO, EVALUATED).ramp())
                .isEqualTo(new VrRampParams(12, 10, 5, 18, new BigDecimal("0.60"), 8, 4, new BigDecimal("0.30")));

        // 상한만 낮춘 입력은 기본 gradient(10)와 비교해 거절된다
        var badRamp = new VrRampInput(null, null, null, 9, null, null, null, null);
        assertThatThrownBy(() -> VrRegistration.resolve(cmd(null, 0, null, badRamp), resolved(4, 0), BigDecimal.ZERO, EVALUATED))
                .hasMessage("VR 전략의 gradient 상한은 초기 gradient 이상이어야 합니다.");
    }
}
