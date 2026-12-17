package com.kista.tradingcore.trading.domain.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class CycleRestartPolicyTest {

    // 손실은 언제나 전부 반영, 수익은 비율만큼만 다음 시드에 넣는다(원장 자릿수 내림)
    @ParameterizedTest(name = "rate={0} start={1} ledger={2} → {3}")
    @CsvSource({
            "100, 1000.00, 1500.00, 1500.00", // 전액 이월(옛 MAX)
            "0,   1000.00, 1500.00, 1000.00", // 시작 금액 유지(옛 MAINTAIN)
            "50,  1000.00, 1500.00, 1250.00", // 수익 500의 절반
            "33,  1000.00, 1000.10, 1000.03", // 0.033 → 0.03 내림
            "50,  1000.00,  800.00,  800.00", // 손실 — 남은 원장 전부
            "0,   1000.00,  800.00,  800.00",
            "50,  1000.00, 1000.00, 1000.00", // 본전
            "50,     0.00,  300.00,  300.00"  // 시작 금액 0 — 수익 기준선 없음
    })
    void nextSeed(int rate, String start, String ledger, String expected) {
        CycleRestartPolicy policy = new CycleRestartPolicy(true, rate);

        assertThat(policy.nextSeed(new BigDecimal(start), new BigDecimal(ledger))).isEqualByComparingTo(expected);
    }

    @Test
    void rejectsPercentOutsideZeroToHundred() {
        assertThatThrownBy(() -> new CycleRestartPolicy(true, 101)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new CycleRestartPolicy(true, -1)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void label() {
        assertThat(CycleRestartPolicy.STOP.label()).isEqualTo("연속 안 함");
        assertThat(new CycleRestartPolicy(true, 50).label()).isEqualTo("재투자 50%");
    }

    @Test
    void inputOverridesOnlyGivenValues() {
        CycleRestartPolicy base = new CycleRestartPolicy(true, 30);

        assertThat(new CycleRestartInput(null, null).applyTo(base)).isEqualTo(base);
        assertThat(new CycleRestartInput(false, null).applyTo(base)).isEqualTo(new CycleRestartPolicy(false, 30));
        assertThat(new CycleRestartInput(null, 70).applyTo(base)).isEqualTo(new CycleRestartPolicy(true, 70));
    }
}
