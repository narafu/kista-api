package com.kista.shared.kernel;

import org.jspecify.annotations.Nullable;

import java.util.UUID;

// 사용자 알림 발송 요청 — 업무 모듈 리스너가 유형·제목·본문을 정해 발행하고, api.notify가 수신 설정·채널을 보고 텔레그램·푸시로 보낸다.
// 동기 이벤트라 트랜잭션 밖(커밋 뒤 리스너 등)에서만 발행한다 — 트랜잭션 안에서 발행하면 텔레그램 HTTP가 그 안에서 돈다
public record UserNotificationRequestedEvent(
        UUID userId,           // 수신자
        @Nullable NotificationType type, // 수신 설정(on/off)을 가르는 유형 — null이면 유형 설정 없이 채널만 따른다(가입 승인·거절)
        String title,          // 푸시 제목
        String html            // 본문(텔레그램 HTML, TelegramHttpClient.html로 조립) — 푸시는 평문으로 바꿔 보낸다
) {
}
