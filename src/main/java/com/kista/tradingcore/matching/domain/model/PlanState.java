package com.kista.tradingcore.matching.domain.model;

// 계획 결과에 딸린 전략별 상태 — 접수 전 가격 캡 재산정(capBuyOrders)과 미리보기 표시가 쓴다
// INFINITE 일반모드: InfinitePosition (표시·캡 공용)
// INFINITE 리버스모드: ReverseInfinite — 캡 재산정 전용 포지션. 회차·기준가가 일반모드 공식이라 화면에는 내보내지 않는다
// VR: VrPosition / PRIVACY·DCA, 그리고 이미 저장된 주문으로 계산을 건너뛴 경우: NONE
public sealed interface PlanState permits InfinitePosition, VrPosition, PlanState.ReverseInfinite, PlanState.None {

    PlanState NONE = new None();

    // 리버스모드 캡 재산정용 상태 — 같은 잔고·종목·전일종가·분할 수로 만든 InfinitePosition을 감싼다
    record ReverseInfinite(InfinitePosition capPosition) implements PlanState {}

    // 상태 없음
    record None() implements PlanState {}
}
