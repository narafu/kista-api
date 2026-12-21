package com.kista.tradingcore.matching.domain.strategy;

import com.kista.tradingcore.matching.domain.model.PrivacyPlan;

import java.math.BigDecimal;

// PRIVACY 전략 전용 입력
// valuationPrice: 자산비 배수 산출용 평가가 (전일종가 등 — 보유가 모두 0이면 null 허용)
// privacyPlan: 당일 기준매매표(커널 입력 변환본) (미수신 시 null → 전략 차원 skip)
// currentPrice: 스케쥴러 시작 시점 현재가 (allocateRemainingBudget 분모 산출용 — preview 시 null)
public record PrivacyInput(
        BigDecimal valuationPrice,
        PrivacyPlan privacyPlan,
        BigDecimal currentPrice
) implements PlanInput {}
