package com.kista.api.notify.adapter.out.gateway;

import com.kista.api.user.application.port.output.UserPort;
import com.kista.api.user.application.port.output.UserSettingsPort;
import com.kista.api.user.domain.model.User;
import com.kista.shared.kernel.NotificationType;
import com.kista.shared.kernel.UserNotificationRequestedEvent;
import com.kista.shared.platform.telegram.TelegramHttpClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.Optional;
import java.util.UUID;

// 사용자 알림의 유일한 발송 통로 — "수신자 조회 → 유형별 수신 설정 → 텔레그램(사용자 봇)·FCM 발송"을 여기서만 한다.
// 업무 모듈 리스너는 이벤트 → (유형, 제목, 본문) 매핑만 하고 UserNotificationRequestedEvent를 발행한다.
// 어떤 실패도 발행자로 전파하지 않는다(매매 흐름이 알림 때문에 끊기지 않게) — 텔레그램이 실패해도 FCM은 시도한다.
@Slf4j
@Component
@RequiredArgsConstructor
public class UserChannelNotifier {

    private final UserPort userPort;                     // 수신자 조회(id → 채널·봇 연결 정보)
    private final UserSettingsPort userSettingsPort;     // 알림 유형별 on/off 설정
    private final TelegramHttpClient telegramHttpClient; // 사용자 봇으로 텔레그램 발송
    private final FcmAdapter fcmAdapter;                 // FCM 발송 — 디바이스 토큰 조회·만료 토큰 정리 포함

    // 동기 @EventListener — 발행 지점이 이미 커밋 뒤이거나 트랜잭션 밖이고, EPR 행을 남기지 않는다
    @EventListener
    public void notify(UserNotificationRequestedEvent event) {
        UUID userId = event.userId();
        NotificationType type = event.type();
        User user;
        try {
            // 1단계: 수신자 조회 — 탈퇴 등으로 없으면 skip
            Optional<User> found = userPort.findById(userId);
            if (found.isEmpty()) {
                log.warn("[userId={}] 알림 요청 수신자를 찾을 수 없어 건너뜀: {}", userId, type);
                return;
            }
            user = found.get();
            // 2단계: 사용자 알림 설정에서 해당 유형이 꺼져 있으면 skip — 유형이 없는 알림은 채널만 본다
            if (type != null && !userSettingsPort.findOrDefault(userId).isNotificationEnabled(type)) return;
        } catch (Exception e) {
            log.warn("[userId={}] {} 알림 수신자 조회 실패 — 유실: {}", userId, type, e.getMessage());
            return;
        }

        // 3단계: 채널 라우팅 — Telegram/FCM 순서 고정, 각 채널 실패는 서로 격리
        if (user.notificationChannel().includesTelegram() && user.hasTelegramBot()) {
            try {
                telegramHttpClient.sendMessage(TelegramHttpClient.Target.USER, user.telegramChatId(), event.html(), user.telegramBotToken());
            } catch (Exception e) {
                log.warn("[userId={}] {} 텔레그램 발송 실패: {}", userId, type, e.getMessage());
            }
        }
        if (user.notificationChannel().includesFcm()) {
            try {
                fcmAdapter.send(userId, event.title(), TelegramHttpClient.toPlainText(event.html())); // FCM은 HTML을 렌더링하지 않는다
            } catch (Exception e) {
                log.warn("[userId={}] {} FCM 발송 실패: {}", userId, type, e.getMessage());
            }
        }
    }
}
