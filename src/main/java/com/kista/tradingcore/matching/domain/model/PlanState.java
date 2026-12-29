package com.kista.tradingcore.matching.domain.model;

import java.math.BigDecimal;

// 계획 결과에 딸린 전략별 상태 — 접수 전 가격 캡 재산정(capBuyOrders)과 미리보기 표시가 쓴다
// INFINITE 일반모드: InfinitePosition (표시·캡 공용)
// INFINITE 리버스모드: ReverseInfinite — 쿼터매수 캡 재산정에 쓰는 원장 예수금만 담는다
// VR: VrPosition / PRIVACY·DCA: NONE
public sealed interface PlanState permits InfinitePosition, VrPosition, PlanState.ReverseInfinite, PlanState.None {

    PlanState NONE = new None();

    // 리버스모드 캡 재산정용 상태 — deposit: 원장 예수금(쿼터 예산 = 1/4)
    record ReverseInfinite(BigDecimal deposit) implements PlanState {}

    // 상태 없음
    record None() implements PlanState {}
}
