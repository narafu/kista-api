package com.kista.shared.kernel;

// 관리자 텔레그램 발송 요청 — api.notify가 동기로 받아 관리자 봇으로 보낸다. UserNotificationRequestedEvent와 같이 트랜잭션 밖에서만 발행한다
public record AdminNotificationRequestedEvent(
        boolean error,  // true면 오류 알림 — app_error_logs에도 남긴다
        String message  // 오류는 원문(발송 측이 이스케이프), 정보는 텔레그램 HTML
) {

    public static AdminNotificationRequestedEvent error(String message) {
        return new AdminNotificationRequestedEvent(true, message);
    }

    public static AdminNotificationRequestedEvent info(String html) {
        return new AdminNotificationRequestedEvent(false, html);
    }
}
