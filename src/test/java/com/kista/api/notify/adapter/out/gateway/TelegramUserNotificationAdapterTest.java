package com.kista.api.notify.adapter.out.gateway;

import java.time.Instant;
import com.kista.shared.support.FixedClockTestConfig;
import com.kista.shared.platform.telegram.TelegramHttpClient;
import com.kista.shared.platform.telegram.TelegramProperties;
import com.kista.api.user.domain.model.User;
import com.kista.api.support.DomainFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.UUID;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

// HTTP 전송 상세는 platform TelegramHttpClientTest가 검증 — 여기선 사용자 봇 토큰·Chat ID와 문구만 확인한다
@ExtendWith(MockitoExtension.class)
class TelegramUserNotificationAdapterTest {

    @Mock TelegramHttpClient telegramHttpClient;

    TelegramUserNotificationAdapter adapter;

    static final TelegramProperties PROPS = new TelegramProperties("admin-token", "admin-chat");

    @BeforeEach
    void setUp() {
        adapter = new TelegramUserNotificationAdapter(telegramHttpClient, PROPS);
    }

    @Test
    void notifyNewUser_sendsPlainMessageToAdminChat() {
        // 승인·거절은 관리자 웹 화면에서만 한다 — 인라인 버튼 없이 일반 메시지로 보낸다
        User user = DomainFixtures.telegramUser(UUID.randomUUID(), "user-bot-token", "user-chat-789");

        adapter.notifyNewUser(DomainFixtures.recipientOf(user));

        verify(telegramHttpClient).sendMessage("admin-chat",
                "🆕 <b>신규 가입 신청</b>\nUID: %s".formatted(user.id()), "admin-token");
        verifyNoMoreInteractions(telegramHttpClient);
    }

    @Test
    void notifyAutoApprovedUser_sendsPlainMessageToAdminChat() {
        User user = DomainFixtures.telegramUser(UUID.randomUUID(), "user-bot-token", "user-chat-789");

        adapter.notifyAutoApprovedUser(DomainFixtures.recipientOf(user));

        verify(telegramHttpClient).sendMessage("admin-chat",
                "🆕 <b>신규 가입 (자동 승인)</b>\nUID: %s".formatted(user.id()), "admin-token");
        verifyNoMoreInteractions(telegramHttpClient);
    }

    @Test
    void notifyRejected_sendsFixedMessage() {
        User user = DomainFixtures.telegramUser(UUID.randomUUID(), "user-bot-token", "user-chat-789")
                .withRejection(Instant.now(FixedClockTestConfig.FIXED));

        adapter.notifyRejected(DomainFixtures.recipientOf(user));

        verify(telegramHttpClient).sendMessage("user-chat-789", "❌ 가입 신청이 거절되었습니다.", "user-bot-token");
    }
}
