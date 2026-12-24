package com.kista.api.notify.adapter.in.event;

import com.kista.api.notify.adapter.out.gateway.UserPushNotificationAdapter;
import com.kista.shared.kernel.UserPushNotificationRequestedEvent;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

// trading-core 알림 리스너(AFTER_COMMIT, 트랜잭션 밖)가 던진 FCM 발송 요청을 받아 UserPushNotificationAdapter로 전달한다.
// 동기 @EventListener — EPR 행을 남기지 않는다. 푸시 유실 허용(옛 스트림 컨슈머 ackOnFailure=true와 같은 정책).
@Slf4j
@Component
@RequiredArgsConstructor
class PushNotificationRequestedListener {

    private final UserPushNotificationAdapter userPushNotificationAdapter; // 사용자 조회·FCM 채널 판정·발송의 단일 진입점

    @EventListener
    void on(UserPushNotificationRequestedEvent event) {
        // 예외가 발행자(매매 알림 리스너)로 번지면 매매 흐름이 끊기므로 여기서 삼킨다
        try {
            userPushNotificationAdapter.pushIfEnabled(event.userId(), event.title(), event.body());
        } catch (Exception e) {
            log.warn("[userId={}] 체결 푸시 발송 실패 — 유실: {}", event.userId(), e.getMessage());
        }
    }
}
