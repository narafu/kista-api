package com.kista.tradingcore.trading.domain.model;

// 이미 요청한 상태인 전략에 같은 상태 전이를 요청(일시중지·재개·종료) — 409
public class StrategyStatusConflictException extends IllegalStateException {
    public StrategyStatusConflictException(String message) {
        super(message);
    }
}
