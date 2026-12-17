package com.kista.tradingcore.trading.domain.model;

import java.math.BigDecimal;

// 전략 수정 인바운드 파라미터
public record UpdateStrategyCommand(
        CycleRestartInput cycleRestart, // null이거나 비어 있으면 기존 값 유지, 지정한 값만 교체
        BigDecimal newSeed // null이면 시드 미변경, non-null이면 총자산 B 교체
) {}
