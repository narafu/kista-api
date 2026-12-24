package com.kista.api.notify.adapter.out.gateway;

import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.FirebaseMessagingException;
import com.google.firebase.messaging.MessagingErrorCode;
import com.google.firebase.messaging.MulticastMessage;
import com.google.firebase.messaging.Notification;
import com.kista.api.notify.domain.model.NotificationRecipient;
import com.kista.api.notify.application.port.output.FcmDeviceTokenPort;
import com.kista.api.notify.application.port.output.UserNotificationPort;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Slf4j
@Component
@RequiredArgsConstructor
public class FcmAdapter implements UserNotificationPort {

    // 토큰 자체가 무효라는 뜻의 오류만 삭제한다 — UNAVAILABLE·INTERNAL·QUOTA_EXCEEDED 같은 일시 장애로 유효 토큰을 잃지 않게
    private static final Set<MessagingErrorCode> INVALID_TOKEN_CODES = Set.of(
            MessagingErrorCode.UNREGISTERED,        // 앱 삭제·토큰 만료
            MessagingErrorCode.INVALID_ARGUMENT,    // 형식이 잘못된 토큰(메시지 본문은 고정 title/body)
            MessagingErrorCode.SENDER_ID_MISMATCH); // 다른 Firebase 프로젝트의 토큰

    private final FcmDeviceTokenPort fcmDeviceTokenPort;
    private final Optional<FirebaseMessaging> firebaseMessaging; // null-safe — 미설정 시 empty

    @Override
    public void notifyNewUser(NotificationRecipient user) {
        // 신규 가입 알림은 관리자 전용 — CompositeAdapter에서 항상 Telegram 경유
    }

    @Override
    public void notifyAutoApprovedUser(NotificationRecipient user) {
        // 신규 가입 알림은 관리자 전용 — CompositeAdapter에서 항상 Telegram 경유
    }

    @Override
    public void notifyApproved(NotificationRecipient user) {
        send(user.userId(), "KISTA 알림", "✅ 가입이 승인되었습니다.");
    }

    @Override
    public void notifyRejected(NotificationRecipient user) {
        send(user.userId(), "KISTA 알림", "❌ 가입이 거절되었습니다.");
    }

    // package-private — 외부 호출은 PushNotificationPort(UserPushNotificationAdapter)를 거쳐 채널 판정을 한 곳에서 한다
    void send(UUID userId, String title, String body) {
        if (firebaseMessaging.isEmpty()) {
            return;
        }
        List<String> tokens = fcmDeviceTokenPort.findTokensByUserId(userId);
        List<String> fids = fcmDeviceTokenPort.findFidsByUserId(userId);
        if (tokens.isEmpty() && fids.isEmpty()) {
            return;
        }
        MulticastMessage message = MulticastMessage.builder()
                .setNotification(Notification.builder().setTitle(title).setBody(body).build())
                .addAllTokens(tokens) // deprecated — 모든 기기가 FID로 옮겨 가면 토큰 경로와 함께 지운다
                .addAllFids(fids)
                .build();
        try {
            var result = firebaseMessaging.get().sendEachForMulticast(message);
            // 응답 순서는 토큰 전부 다음 FID 전부다(MulticastMessage 계약). 무효 대상만 삭제하고 일시 실패는 남겨 다음 발송에서 재시도한다
            for (int i = 0; i < result.getResponses().size(); i++) {
                var response = result.getResponses().get(i);
                if (response.isSuccessful()) {
                    continue;
                }
                MessagingErrorCode code = response.getException() == null ? null : response.getException().getMessagingErrorCode();
                if (code != null && INVALID_TOKEN_CODES.contains(code)) { // Set.of는 null 조회 시 NPE
                    log.warn("[userId={}] FCM 무효 대상 삭제({})", userId, code);
                    if (i < tokens.size()) {
                        fcmDeviceTokenPort.delete(userId, tokens.get(i));
                    } else {
                        fcmDeviceTokenPort.deleteInstallation(userId, fids.get(i - tokens.size()));
                    }
                } else {
                    log.warn("[userId={}] FCM 전송 실패, 대상 유지({})", userId, code);
                }
            }
        } catch (FirebaseMessagingException e) {
            log.error("[userId={}] FCM 전송 오류", userId, e);
        }
    }
}
