package com.kista.shared.kernel;

// 관리자 알림 발송 요청 — api.notify가 동기로 받아 관리자마다 정한 수단으로 보낸다. UserNotificationRequestedEvent와 같이 트랜잭션 밖에서만 발행한다
public record AdminNotificationRequestedEvent(
        AdminNotificationType type, // 관리자가 켜고 끄는 단위
        boolean error,  // true면 app_error_logs에도 남긴다
        String message  // 오류는 원문(발송 측이 이스케이프), 정보는 텔레그램 HTML
) {

    public static AdminNotificationRequestedEvent error(String message) {
        return new AdminNotificationRequestedEvent(AdminNotificationType.ERROR, true, message);
    }

    // 오류 로그에 남기지 않는 알림 — 경고처럼 type이 ERROR일 수도 있다
    public static AdminNotificationRequestedEvent info(AdminNotificationType type, String html) {
        return new AdminNotificationRequestedEvent(type, false, html);
    }
}
