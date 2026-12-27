package com.kista.tradingcore.trading.application.service;

// 이 거래일은 원장이 이미 닫혀 리포트 결과를 쓰지 않았다 — 저장 전 실패지만 재시도해도 쓸 수 없고, 그날 마커가 있어도 이 체결을 결산한 것이 아니다
class LedgerClosedException extends IllegalStateException {
    LedgerClosedException(String message) {
        super(message);
    }
}
