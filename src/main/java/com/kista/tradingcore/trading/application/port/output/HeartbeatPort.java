package com.kista.tradingcore.trading.application.port.output;

// 스케쥴러 정상 실행 신호 — 외부 감시(healthchecks.io)가 시간 내 신호 없으면 알림 (dead-man's switch)
public interface HeartbeatPort {
    void ping(); // 하루 1회 — 그날 개장·마감 배치가 모두 끝났거나 휴장
}
