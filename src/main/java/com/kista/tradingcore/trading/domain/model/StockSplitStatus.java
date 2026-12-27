package com.kista.tradingcore.trading.domain.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

// 분할 처리 상태
@Getter
@RequiredArgsConstructor
public enum StockSplitStatus {
    DETECTED("처리 대상"),
    DISMISSED("해제");

    private final String label; // 한국어 표시 이름
}
