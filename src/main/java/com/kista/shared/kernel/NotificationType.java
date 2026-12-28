package com.kista.shared.kernel;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.util.Optional;

// 사용자별 알림 on/off 단위 — user(설정 저장)·trading/finance(발송 전 활성 여부 확인)가 공유.
// 상수명 byte-identical 유지 필수 — user_notification_prefs.type 컬럼값과 직결.
@Getter
@RequiredArgsConstructor
public enum NotificationType {
    TRADING_ALERT("매매 결산"),     // 하루 매매 결산
    CYCLE_ALERT("진행 상황"),       // 사이클 종료·새 사이클 시작·DCA 미주문
    PROBLEM_ALERT("문제 알림"),     // 매매 오류·예수금/수량 부족·개장 전 부족 경고·전략 자동 일시정지
    API_KEY_ALERT("API 키 만료"),   // 증권사 API 키 만료 임박·당일
    MARKET_ALERT("장 시작/마감"),   // 미국 장 개시·마감
    FINANCE_REMINDER("가계부 등록"); // 월말 가계부 미등록

    private final String label; // 한국어 표시 이름 (메타 번들)

    // 안전한 파싱 — 대소문자 무시, 불일치 시 empty 반환
    public static Optional<NotificationType> tryParse(String value) {
        if (value == null) return Optional.empty();
        try {
            return Optional.of(valueOf(value.toUpperCase()));
        } catch (IllegalArgumentException _) {
            return Optional.empty();
        }
    }
}
