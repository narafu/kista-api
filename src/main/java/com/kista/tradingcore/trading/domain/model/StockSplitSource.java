package com.kista.tradingcore.trading.domain.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

// 분할 감지 경로
@Getter
@RequiredArgsConstructor
public enum StockSplitSource {
    CORPORATE_ACTION("분할 공시"),
    PRICE_CHECK("시세 비교"),
    BROKER_PRICE("증권사 현재가"),
    ADMIN("관리자 등록");

    private final String label; // 한국어 표시 이름
}
