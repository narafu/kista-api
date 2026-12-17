package com.kista.tradingcore.matching.domain.strategy;

// 전략별 계획 입력 — 각 CycleOrderStrategy 구현체는 자기 타입만 받는다
public sealed interface PlanInput permits InfiniteInput, PrivacyInput, VrInput, DcaInput {}
