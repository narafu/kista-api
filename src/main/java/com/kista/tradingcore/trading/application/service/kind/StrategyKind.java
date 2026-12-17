package com.kista.tradingcore.trading.application.service.kind;

import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.matching.domain.strategy.PlanInput;

// 전략 종류별 차이를 모은 진입점 — 공통 서비스가 종류를 묻지 않도록 종류 패키지에 구현이 하나씩 있다
public interface StrategyKind {

    StrategyType type();

    // 주문 계획 커널에 넘길 종류별 입력을 DB·시세에서 조립한다 (CycleOrderComputer가 호출)
    PlanInput loadPlanInput(PlanRequest request);
}
