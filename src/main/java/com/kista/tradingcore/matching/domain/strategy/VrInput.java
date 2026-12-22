package com.kista.tradingcore.matching.domain.strategy;

import java.math.BigDecimal;

// VR 전략 전용 입력
// value: 현재 V값 (사이클 시작 시 StrategyCycleVrDetail.value 스냅샷에서 로드)
// bandWidth: 밴드 폭 % (StrategyVrDetail.bandWidth)
// poolLimit: 개장 USD pool×StrategyCycleVrDetail.poolLimitRate로 파생한 pool 상한 금액
// poolUsed: 이번 주기에 이미 사용한 pool 누적 금액
// referencePrice: bootstrap 매수의 캡 기준가 — 현재가가 없으면 전일종가로 대체(fallback 허용)
public record VrInput(
        BigDecimal value,
        BigDecimal bandWidth,
        BigDecimal poolLimit,
        BigDecimal poolUsed,
        BigDecimal referencePrice
) implements PlanInput {}
