package com.kista.tradingcore.matching.domain.model;

// VR 롤오버 보류 사유 — strategy_cycle.vr_rollover_hold_reason에 저장(VARCHAR(20), 상수 이름 변경 금지)
public enum VrRolloverHoldReason {
    NEGATIVE_DEPOSIT,   // 인출 반영 후 예수금 음수
    NON_POSITIVE_VALUE  // 다음 주기 V′ ≤ 0
}
