package com.kista.tradingcore.trading.application.event;

// 관리자 매매 오류 알림 — 예외 원문처럼 내부 정보가 실릴 수 있어 사용자에게 보내지 않는다. 사용자 문장은 TradingProblemEvent로 따로 발행한다
public record TradingErrorEvent(String message) {}
