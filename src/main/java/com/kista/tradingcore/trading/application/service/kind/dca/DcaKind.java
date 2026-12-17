package com.kista.tradingcore.trading.application.service.kind.dca;

import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.matching.domain.strategy.DcaInput;
import com.kista.tradingcore.matching.domain.strategy.PlanInput;
import com.kista.tradingcore.trading.application.service.kind.PlanRequest;
import com.kista.tradingcore.trading.application.service.kind.StrategyKind;
import org.springframework.stereotype.Component;

// DCA 종류 핸들러 — 회차 입력은 호출부(DcaPlanInputCollector)가 수집해 넘긴다, 없으면 빈 입력
@Component
public class DcaKind implements StrategyKind {

    @Override
    public StrategyType type() {
        return StrategyType.DCA;
    }

    @Override
    public PlanInput loadPlanInput(PlanRequest request) {
        return request.dcaInputs() == null ? DcaInput.EMPTY : request.dcaInputs();
    }
}
