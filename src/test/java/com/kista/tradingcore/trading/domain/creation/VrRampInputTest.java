package com.kista.tradingcore.trading.domain.creation;

import com.kista.tradingcore.trading.domain.model.RecurringMode;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.matching.domain.model.StrategyVrDetail;
import com.kista.tradingcore.trading.domain.model.RegisterStrategyCommand;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class VrRampInputTest {

    @Test
    void withDefaults_accumulate() {
        VrRampParams p = VrRampInput.NONE.withDefaults(100);
        assertThat(p.initialGradient()).isEqualTo(10);
        assertThat(p.gGraceWeeks()).isEqualTo(52);
        assertThat(p.gStepWeeks()).isEqualTo(52);
        assertThat(p.gMax()).isEqualTo(20);
        assertThat(p.initialPoolLimitRate()).isEqualByComparingTo(BigDecimal.ONE);
        assertThat(p.pGraceWeeks()).isEqualTo(52);
        assertThat(p.pStepWeeks()).isEqualTo(26);
        assertThat(p.poolLimitFloor()).isEqualByComparingTo("0.5");
    }

    @Test
    void withDefaults_hold() {
        VrRampParams p = VrRampInput.NONE.withDefaults(0);
        assertThat(p.initialGradient()).isEqualTo(10);
        assertThat(p.gMax()).isEqualTo(20);
        assertThat(p.initialPoolLimitRate()).isEqualByComparingTo("0.75");
        assertThat(p.poolLimitFloor()).isEqualByComparingTo("0.5");
    }

    @Test
    void withDefaults_withdraw() {
        VrRampParams p = VrRampInput.NONE.withDefaults(-100);
        assertThat(p.initialGradient()).isEqualTo(40);
        assertThat(p.gMax()).isEqualTo(50);
        assertThat(p.initialPoolLimitRate()).isEqualByComparingTo("0.1");
        assertThat(p.poolLimitFloor()).isEqualByComparingTo("0.1");
    }

    @Test
    void withDefaults_explicitValuesWin() {
        VrRampInput in = new VrRampInput(11, 1, 2, 33, new BigDecimal("0.6"), 3, 4, new BigDecimal("0.2"));
        VrRampParams p = in.withDefaults(-100);
        assertThat(p.initialGradient()).isEqualTo(11);
        assertThat(p.gGraceWeeks()).isEqualTo(1);
        assertThat(p.gStepWeeks()).isEqualTo(2);
        assertThat(p.gMax()).isEqualTo(33);
        assertThat(p.initialPoolLimitRate()).isEqualByComparingTo("0.6");
        assertThat(p.pGraceWeeks()).isEqualTo(3);
        assertThat(p.pStepWeeks()).isEqualTo(4);
        assertThat(p.poolLimitFloor()).isEqualByComparingTo("0.2");
    }

    // 0은 램프 비활성·유예 없음을 뜻하는 명시값 — 생략(null)과 달리 기본값으로 바꾸지 않는다
    @Test
    void withDefaults_explicitZerosKept() {
        VrRampInput in = new VrRampInput(10, 0, 0, 0, new BigDecimal("0.60"), 0, 0, BigDecimal.ZERO);
        assertThat(in.withDefaults(0)).isEqualTo(new VrRampParams(10, 0, 0, 0, new BigDecimal("0.60"), 0, 0, BigDecimal.ZERO));
    }

    private static StrategyVrDetail detail() {
        return new StrategyVrDetail(UUID.randomUUID(), 2, new BigDecimal("15.00"), 100, 12, 30, 13, 25,
                new BigDecimal("0.80"), 31, 14, new BigDecimal("0.30"));
    }

    @Test
    void inheritFrom_nullFieldsTakeCurrent() {
        StrategyVrDetail d = detail();
        VrRampParams p = VrRampInput.NONE.inheritFrom(d);
        assertThat(p).isEqualTo(new VrRampParams(d.initialGradient(), d.gGraceWeeks(), d.gStepWeeks(), d.gMax(),
                d.initialPoolLimitRate(), d.pGraceWeeks(), d.pStepWeeks(), d.poolLimitFloor()));
    }

    @Test
    void inheritFrom_explicitFieldOverrides() {
        StrategyVrDetail d = detail();
        VrRampParams p = new VrRampInput(15, null, null, null, null, null, null, null).inheritFrom(d);
        assertThat(p.initialGradient()).isEqualTo(15);
        assertThat(p.gGraceWeeks()).isEqualTo(d.gGraceWeeks());
        assertThat(p.gStepWeeks()).isEqualTo(d.gStepWeeks());
        assertThat(p.gMax()).isEqualTo(d.gMax());
        assertThat(p.initialPoolLimitRate()).isEqualTo(d.initialPoolLimitRate());
        assertThat(p.pGraceWeeks()).isEqualTo(d.pGraceWeeks());
        assertThat(p.pStepWeeks()).isEqualTo(d.pStepWeeks());
        assertThat(p.poolLimitFloor()).isEqualTo(d.poolLimitFloor());
    }

    @Test
    void registerCommand_nullRamp_normalizedToNone() {
        RegisterStrategyCommand cmd = new RegisterStrategyCommand(StrategyType.VR, null, null, null, null, null, null,
                null, null, null, null, null, null, null);
        assertThat(cmd.vrRamp()).isEqualTo(VrRampInput.NONE);
    }

    // 메타 번들용 모드별 기본값표 — 대표 금액(+1/0/-1)으로 withDefaults 표와 같은 값이 나온다
    @Test
    void defaultsFor_matchesWithDefaultsPerMode() {
        assertThat(VrRampInput.defaultsFor(RecurringMode.DEPOSIT)).isEqualTo(VrRampInput.NONE.withDefaults(100));
        assertThat(VrRampInput.defaultsFor(RecurringMode.HOLD)).isEqualTo(VrRampInput.NONE.withDefaults(0));
        assertThat(VrRampInput.defaultsFor(RecurringMode.WITHDRAW)).isEqualTo(VrRampInput.NONE.withDefaults(-100));
    }
}
