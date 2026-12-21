package com.kista.tradingcore.matching.domain.strategy;

import java.math.BigDecimal;

// VR 전략 전용 입력
// value: 현재 V값 (사이클 시작 시 StrategyCycleVrDetail.value 스냅샷에서 로드)
// bandWidth: 밴드 폭 % (StrategyVrDetail.bandWidth)
// poolLimit: 개장 USD pool×StrategyCycleVrDetail.poolLimitRate로 파생한 pool 상한 금액
// poolUsed: 이번 주기에 이미 사용한 pool 누적 금액
// referencePrice: BUY bootstrap(V=0,pool>0)·일반 사다리 캡 판정 공용 기준가 — currentPrice 없으면 전일종가로 대체(fallback 허용)
// currentPrice: 스케쥴러 시작 시점 실시간 현재가
// recurringAmount: nextValue() 공식(롤오버 V′ 계산)용
public record VrInput(
        BigDecimal value,
        BigDecimal bandWidth,
        BigDecimal poolLimit,
        BigDecimal poolUsed,
        BigDecimal referencePrice,
        BigDecimal currentPrice,
        int recurringAmount
) implements PlanInput {}
