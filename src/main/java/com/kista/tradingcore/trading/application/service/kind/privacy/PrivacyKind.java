package com.kista.tradingcore.trading.application.service.kind.privacy;

import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.matching.domain.strategy.PlanInput;
import com.kista.tradingcore.matching.domain.strategy.PrivacyInput;
import com.kista.tradingcore.trading.application.service.kind.PlanRequest;
import com.kista.tradingcore.trading.application.service.kind.StrategyKind;
import org.springframework.stereotype.Component;

// PRIVACY 종류 핸들러
@Component
public class PrivacyKind implements StrategyKind {

    @Override
    public StrategyType type() {
        return StrategyType.PRIVACY;
    }

    // 평가가는 전일종가만 쓴다 — cycle_position 종가 자리엔 수동 체결 보정의 체결가가 섞인다. 필요한데 없으면 커널이 PrivacyValuationException으로 막는다
    @Override
    public PlanInput loadPlanInput(PlanRequest request) {
        return new PrivacyInput(request.prevClosePrice(),
                request.privacyBase() == null ? null : request.privacyBase().toPlan());
    }
}
