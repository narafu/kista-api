package com.kista.api.notify.adapter.out.gateway;

import com.kista.api.user.application.port.output.UserPort;
import com.kista.api.user.domain.model.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

// FCM 푸시 라우팅의 단일 지점 — "사용자 조회 → FCM 채널 포함 여부 → FcmAdapter 발송" 판정을 여기에만 둔다.
// PushNotificationRequestedListener(trading-core 체결 푸시)와 UserChannelNotifier가 함께 쓴다.
@Slf4j
@Component
@RequiredArgsConstructor
public class UserPushNotificationAdapter {

    private final UserPort userPort;     // 수신자 알림 채널 조회
    private final FcmAdapter fcmAdapter; // FCM 발송 — 디바이스 토큰 조회·만료 토큰 정리 포함

    // 사용자의 notificationChannel이 FCM을 포함할 때만 푸시한다.
    // 사용자가 없으면 조용히 skip한다(탈퇴 직후 도착한 체결 푸시 등 정상 경로)
    public void pushIfEnabled(UUID userId, String title, String body) {
        // 1단계: 수신자 조회 — 탈퇴 직후 도착한 요청 등 없으면 정상 skip
        Optional<User> user = userPort.findById(userId);
        if (user.isEmpty()) {
            log.debug("[userId={}] 푸시 수신자를 찾을 수 없어 건너뜀", userId);
            return;
        }
        // 2단계: 채널이 FCM을 포함할 때만 발송
        if (user.get().notificationChannel().includesFcm()) {
            fcmAdapter.send(userId, title, body);
        }
    }
}
