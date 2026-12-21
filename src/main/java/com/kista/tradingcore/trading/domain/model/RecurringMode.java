package com.kista.tradingcore.trading.domain.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

// VR 전략 정기 입출금 방향 — 전략 생성 정책 어휘(admin RuntimeSettings + trading 전략 생성 해석 공용)
@Getter
@RequiredArgsConstructor
public enum RecurringMode {
    DEPOSIT("적립"), // 정기 적립
    HOLD("거치"), // 거치(정기 입출금 없음)
    WITHDRAW("인출"); // 정기 인출

    private final String label; // 한국어 표시 이름 (메타 번들)

    // signed recurringAmount → 방향 (양수 적립, 음수 인출, 0 거치)
    public static RecurringMode ofAmount(int recurringAmount) {
        if (recurringAmount > 0) return DEPOSIT;
        if (recurringAmount < 0) return WITHDRAW;
        return HOLD;
    }
}
