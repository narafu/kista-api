package com.kista.tradingcore.trading.application.service.kind.dca;

import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.matching.domain.strategy.DcaInput;
import com.kista.tradingcore.matching.domain.strategy.PlanInput;
import com.kista.tradingcore.trading.application.port.output.StrategyDcaDetailPort;
import com.kista.tradingcore.trading.application.service.kind.CreationDraft;
import com.kista.tradingcore.trading.application.service.kind.CreationSaved;
import com.kista.tradingcore.trading.application.service.kind.PlanRequest;
import com.kista.tradingcore.trading.application.service.kind.StrategyKind;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

// DCA 종류 핸들러 — 회차 입력은 호출부(DcaPlanInputCollector)가 수집해 넘긴다, 없으면 빈 입력
@Component
@RequiredArgsConstructor
public class DcaKind implements StrategyKind {

    private final StrategyDcaDetailPort dcaDetailPort;

    @Override
    public StrategyType type() {
        return StrategyType.DCA;
    }

    @Override
    public PlanInput loadPlanInput(PlanRequest request) {
        return request.dcaInputs() == null ? DcaInput.EMPTY : request.dcaInputs();
    }

    // DCA 버전 규칙 (ruleKey는 호출부가 확정). 사이클 상세 없음
    @Override
    public void saveCreationDetail(CreationSaved saved, CreationDraft draft) {
        dcaDetailPort.save(saved.version().id(), draft.dca());
    }
}
