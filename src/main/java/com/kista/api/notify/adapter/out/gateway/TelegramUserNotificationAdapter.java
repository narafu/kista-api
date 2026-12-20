package com.kista.api.notify.adapter.out.gateway;

import com.kista.shared.platform.telegram.TelegramHttpClient;
import com.kista.shared.platform.telegram.TelegramProperties;
import com.kista.api.notify.domain.model.NotificationRecipient;
import com.kista.api.notify.application.port.output.UserNotificationPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
class TelegramUserNotificationAdapter implements UserNotificationPort {

    private final TelegramHttpClient telegramHttpClient; // 공통 HTTP 전송 유틸
    private final TelegramProperties props;              // 관리자 봇 설정

    @Override
    public void notifyNewUser(NotificationRecipient user) {
        // 관리자에게 신규 가입 알림(승인·거절은 관리자 웹 화면에서) — 닉네임은 사용자 입력이라 HTML 이스케이프(관리자 채팅 마크업 주입·파싱 실패 방지)
        String text = "🆕 <b>신규 가입 신청</b>\n닉네임: %s\nUID: %s".formatted(TelegramHttpClient.escapeHtml(user.nickname()), user.userId());
        telegramHttpClient.sendMessage(props.chatId(), text, props.botToken());
    }

    @Override
    public void notifyAutoApprovedUser(NotificationRecipient user) {
        // 승인 불필요 설정으로 즉시 활성화된 신규 가입 — 관리자 조치 불필요라 정보만 전달
        String text = "🆕 <b>신규 가입 (자동 승인)</b>\n닉네임: %s\nUID: %s".formatted(TelegramHttpClient.escapeHtml(user.nickname()), user.userId());
        telegramHttpClient.sendMessage(props.chatId(), text, props.botToken());
    }

    @Override
    public void notifyApproved(NotificationRecipient user) {
        sendIfLinked(user, "✅ 가입이 승인되었습니다.");
    }

    @Override
    public void notifyRejected(NotificationRecipient user) {
        sendIfLinked(user, "❌ 가입 신청이 거절되었습니다.");
    }

    // 사용자 봇 연결 시에만 발송 — 미연결 시 조용히 skip
    private void sendIfLinked(NotificationRecipient user, String text) {
        if (!user.hasTelegramBot()) return;
        telegramHttpClient.sendMessage(user.telegramChatId(), text, user.telegramBotToken());
    }
}
