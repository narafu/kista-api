package com.kista.tradingcore.trading.application.service.kind;

import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.matching.domain.strategy.DcaInput;
import com.kista.tradingcore.trading.application.service.kind.dca.DcaKind;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class StrategyKindsTest {

    @Test
    @DisplayName("등록된 종류는 type()으로 찾고, 없는 종류는 즉시 실패한다")
    void of_registeredAndMissing() {
        StrategyKinds kinds = new StrategyKinds(List.of(new DcaKind(null, null, null, null)));

        assertThat(kinds.of(StrategyType.DCA)).isInstanceOf(DcaKind.class);
        assertThatThrownBy(() -> kinds.of(StrategyType.VR)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("DCA 입력 — 호출부 수집값이 없으면 빈 입력, 있으면 그대로")
    void dcaKind_passesCollectedInputs() {
        DcaKind kind = new DcaKind(null, null, null, null);
        DcaInput collected = new DcaInput(List.of());

        assertThat(kind.loadPlanInput(new PlanRequest(null, null, null, null, null, null, null))).isSameAs(DcaInput.EMPTY);
        assertThat(kind.loadPlanInput(new PlanRequest(null, null, null, null, null, null, collected))).isSameAs(collected);
    }
}
