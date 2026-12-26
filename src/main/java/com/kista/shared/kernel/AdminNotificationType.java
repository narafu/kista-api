package com.kista.shared.kernel;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

import java.util.Optional;

// 관리자별 알림 on/off 단위 — 발행 모듈이 AdminNotificationRequestedEvent에 싣고 user(설정 저장)·notify(발송 판정)가 읽는다
@Getter
@RequiredArgsConstructor
public enum AdminNotificationType {
    ERROR("오류·경보"),     // 매매·스케쥴러 오류, 기준 매매표 경보, 투자금 부족, 캘린더 변경
    SIGNUP("가입 신청"),    // 신규 가입·자동 승인·재신청
    SYSTEM("작업·안내");    // 스케쥴러 완료·건너뜀, 휴장, 탈퇴 처리 완료

    private final String label; // 한국어 표시 이름 (메타 번들)

    // 안전한 파싱 — 대소문자 무시, 불일치 시 empty 반환
    public static Optional<AdminNotificationType> tryParse(String value) {
        if (value == null) return Optional.empty();
        try {
            return Optional.of(valueOf(value.toUpperCase()));
        } catch (IllegalArgumentException _) {
            return Optional.empty();
        }
    }
}
