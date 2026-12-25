package com.kista.api.user.application.service;

import org.springframework.transaction.annotation.Propagation;
import com.kista.api.user.domain.model.User;
import com.kista.shared.kernel.NotificationChannel;
import com.kista.api.user.application.port.output.TelegramBotInfoPort;
import com.kista.api.user.application.port.output.UserPort;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

// 사용자 프로필/설정 서비스 — 텔레그램 연동, 알림 채널, 닉네임
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional
public class UserProfileService {

    private final UserPort userPort;
    private final TelegramBotInfoPort telegramBotInfoPort; // 봇 토큰 검증 + username 취득

    @Transactional(propagation = Propagation.NOT_SUPPORTED) // 텔레그램 봇 확인 HTTP 포함 — 트랜잭션 없이 실행(단건 저장은 JPA auto-commit)
    public void updateTelegram(UUID userId, String botToken, String chatId) {
        // botToken 유효성 검증 + username 취득 (실패 시 IllegalArgumentException)
        String botUsername = telegramBotInfoPort.getUsername(botToken);
        User user = userPort.findByIdOrThrow(userId);
        // 봇을 연결하면 알림 채널에 텔레그램을 더한다 — 채널을 따로 고르지 않아도 매매 리포트가 텔레그램으로 온다
        User saved = userPort.save(user.withTelegram(botToken, chatId, botUsername)
                .withNotificationChannel(user.notificationChannel().withTelegram()));
        log.info("[userId={}] 텔레그램 설정 업데이트: botUsername={}", userId, botUsername);
    }

    public void removeTelegram(UUID userId) {
        User user = userPort.findByIdOrThrow(userId);
        // 봇을 해제하면 알림 채널에서 텔레그램을 뺀다 — 연결 없는 텔레그램 채널이 남지 않도록
        User saved = userPort.save(user.withTelegram(null, null, null)
                .withNotificationChannel(user.notificationChannel().withoutTelegram()));
        log.info("[userId={}] 텔레그램 설정 해제", userId);
    }

    public void updateNotificationChannel(UUID userId, NotificationChannel channel) {
        User user = userPort.findByIdOrThrow(userId);
        User saved = userPort.save(user.withNotificationChannel(channel));
        log.info("[userId={}] 알림 채널 변경: channel={}", userId, channel);
    }

    public void updateNickname(UUID userId, String nickname) {
        User user = userPort.findByIdOrThrow(userId);
        userPort.save(user.withNickname(nickname.strip()));
        log.info("[userId={}] 닉네임 변경", userId);
    }
}
