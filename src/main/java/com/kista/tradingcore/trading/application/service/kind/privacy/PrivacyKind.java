package com.kista.tradingcore.trading.application.service.kind.privacy;

import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.matching.domain.strategy.PlanInput;
import com.kista.tradingcore.matching.domain.strategy.PrivacyInput;
import com.kista.tradingcore.trading.application.port.output.CyclePositionPort;
import com.kista.tradingcore.trading.application.service.kind.PlanRequest;
import com.kista.tradingcore.trading.application.service.kind.StrategyKind;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;

// PRIVACY 종류 핸들러
@Component
@RequiredArgsConstructor
public class PrivacyKind implements StrategyKind {

    private final CyclePositionPort cyclePositionPort;

    @Override
    public StrategyType type() {
        return StrategyType.PRIVACY;
    }

    // 평가가: 최신 cycle_position 종가(추가 투입 반영 행), 없으면 전일종가
    @Override
    public PlanInput loadPlanInput(PlanRequest request) {
        BigDecimal valuationPrice = request.prevClosePrice();
        if (request.cycle() != null) {
            valuationPrice = cyclePositionPort.findLatestOne(request.cycle().id())
                    .map(CyclePosition::closingPrice).orElse(null);
            if (valuationPrice == null) valuationPrice = request.prevClosePrice();
        }
        return new PrivacyInput(valuationPrice,
                request.privacyBase() == null ? null : request.privacyBase().toPlan(), request.currentPrice());
    }
}
