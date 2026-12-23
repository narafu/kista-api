package com.kista.tradingcore.trading.domain.creation;

import com.kista.shared.kernel.StrategyTicker;

import java.math.BigDecimal;

// 등록 정책 해석(StrategyKind.resolveCreation)이 실제로 읽는 원시값만 담는다 — RegisterStrategyCommand 전체를 넘기지 않는다.
// StrategyCreationService가 RegisterStrategyCommand에서 값을 꺼내 이 타입으로 변환해 전달한다.
public record StrategyCreationRequest(
        StrategyTicker ticker,          // null이면 설정 기본값
        Integer divisionCount,           // null = 미입력 (INFINITE 전용)
        Integer intervalWeeks,           // VR 전용, null 허용
        BigDecimal bandWidth,            // VR 전용, null 허용
        Integer recurringAmount          // VR 전용, null 허용
) {}
