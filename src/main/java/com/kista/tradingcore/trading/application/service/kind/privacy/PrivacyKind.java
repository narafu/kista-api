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

    // 평가가: 전일종가, 없으면 최신 cycle_position 종가 — 수동 체결 보정 행은 종가 자리에 체결가가 들어가므로 먼저 쓰지 않는다
    @Override
    public PlanInput loadPlanInput(PlanRequest request) {
        BigDecimal valuationPrice = request.prevClosePrice();
        if (valuationPrice == null && request.cycle() != null) {
            valuationPrice = cyclePositionPort.findLatestOne(request.cycle().id())
                    .map(CyclePosition::closingPrice).orElse(null);
        }
        return new PrivacyInput(valuationPrice,
                request.privacyBase() == null ? null : request.privacyBase().toPlan());
    }
}
