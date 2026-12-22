package com.kista.tradingcore.trading.domain.creation;

import com.kista.shared.kernel.StrategyTicker;

import java.math.BigDecimal;

// 런타임 생성 정책을 적용한 뒤 저장·검증에 전달하는 값 묶음 (종류별 해석은 StrategyKind.resolveCreation)
public record ResolvedCreation(StrategyTicker ticker, int divisionCount, Integer intervalWeeks,
                               BigDecimal bandWidth, Integer recurringAmount) {}
