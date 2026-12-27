package com.kista.tradingcore.trading.domain.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

// 전략별 분할 반영 상태
@Getter
@RequiredArgsConstructor
public enum SplitApplicationStatus {
    PENDING("반영 대기"),
    APPLIED("반영 완료");

    private final String label; // 한국어 표시 이름
}
