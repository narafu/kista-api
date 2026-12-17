package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.PlanCommon;
import com.kista.tradingcore.matching.domain.strategy.PlanInput;
import com.kista.tradingcore.trading.application.service.kind.PlanRequest;
import com.kista.tradingcore.trading.application.service.kind.StrategyKinds;
import com.kista.tradingcore.trading.domain.model.Strategy;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

// TradingService/TradingPreviewService가 공유하던 주문 계획 공통부 추출
// '종류 핸들러에서 입력(PlanInput) 받기 → 커널 plan()'만 수행 — 저장·알림·반환 변환은 호출측 책임
@Component
@RequiredArgsConstructor
class CycleOrderComputer {

    private final CycleOrderStrategies cycleStrategies;   // 전략 타입별 주문 전략 라우터(커널)
    private final StrategyKinds strategyKinds;            // 전략 종류별 입력 조립 핸들러

    // 전략 계산 + 주문 유효성 검증을 묶어 계산만 수행 (부수효과 없음)
    // Optional.empty() = 전략 차원 skip (예: PRIVACY 기준매매표 미수신)
    Optional<CycleOrderStrategy.OrderPlan> compute(AccountBalance balance, UUID accountId, PlanRequest request) {
        Strategy strategy = request.strategy();
        PlanInput input = strategyKinds.of(strategy.type()).loadPlanInput(request);
        return cycleStrategies.of(strategy.type())
                .planChecked(new PlanCommon(balance, strategy.ticker(), request.tradeDate(), accountId), input);
    }
}
