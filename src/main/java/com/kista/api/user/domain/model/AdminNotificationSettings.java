package com.kista.api.user.domain.model;

import com.kista.shared.kernel.AdminNotificationType;
import com.kista.shared.kernel.NotificationChannel;
import org.jspecify.annotations.Nullable;
import org.springframework.modulith.NamedInterface;

import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

// 관리자 한 명의 관리자 알림 설정 — 개인 알림 설정(User·UserSettings)과 따로 둔다. 개인 알림을 꺼도 관리자 알림은 간다
@NamedInterface("api") // notify가 받는 사람을 고를 때 읽는다
public record AdminNotificationSettings(
        UUID userId,                             // 관리자 회원 ID
        NotificationChannel channel,             // 관리자 알림 수단
        @Nullable String telegramBotToken,       // 관리자 알림 전용 봇 토큰 (복호화 값)
        @Nullable String telegramChatId,         // 관리자 알림을 받을 Chat ID
        @Nullable String telegramBotUsername,    // 봇 username (공개 정보)
        Set<AdminNotificationType> disabledTypes // 꺼 둔 종류
) {
    public AdminNotificationSettings {
        disabledTypes = Set.copyOf(disabledTypes);
    }

    // 저장된 설정이 없는 관리자 — 일반 회원의 기본 수단과 같고 모든 종류를 받는다
    public static AdminNotificationSettings defaultFor(UUID userId) {
        return new AdminNotificationSettings(userId, User.DEFAULT_CHANNEL, null, null, null, Set.of());
    }

    // 봇을 연결하면 수단에 텔레그램을 더한다
    public AdminNotificationSettings withTelegram(String botToken, String chatId, String botUsername) {
        return new AdminNotificationSettings(userId, channel.withTelegram(), botToken, chatId, botUsername, disabledTypes);
    }

    // 봇을 해제하면 수단에서 텔레그램을 뺀다
    public AdminNotificationSettings withoutTelegram() {
        return new AdminNotificationSettings(userId, channel.withoutTelegram(), null, null, null, disabledTypes);
    }

    public AdminNotificationSettings withChannel(NotificationChannel newChannel) {
        // 봇 없이 텔레그램만 고르면 아무 알림도 받지 못한다
        if (newChannel.includesTelegram() && !hasTelegramBot()) {
            throw new IllegalArgumentException("텔레그램 봇을 먼저 연결해야 합니다.");
        }
        return new AdminNotificationSettings(userId, newChannel, telegramBotToken, telegramChatId, telegramBotUsername, disabledTypes);
    }

    public AdminNotificationSettings withType(AdminNotificationType type, boolean enabled) {
        Set<AdminNotificationType> updated = EnumSet.noneOf(AdminNotificationType.class);
        updated.addAll(disabledTypes);
        if (enabled) updated.remove(type);
        else updated.add(type);
        return new AdminNotificationSettings(userId, channel, telegramBotToken, telegramChatId, telegramBotUsername, updated);
    }

    public boolean hasTelegramBot() {
        return telegramBotToken != null && !telegramBotToken.isBlank() && telegramChatId != null;
    }

    public boolean isEnabled(AdminNotificationType type) {
        return !disabledTypes.contains(type);
    }

    // 어떤 관리자 알림도 받지 않는 설정
    public boolean isOff() {
        return channel == NotificationChannel.NONE || disabledTypes.size() == AdminNotificationType.values().length;
    }

    // 봇 토큰·Chat ID가 로그에 남지 않게 뺀다
    @Override
    public String toString() {
        return "AdminNotificationSettings[userId=" + userId + ", channel=" + channel
                + ", hasTelegramBot=" + hasTelegramBot() + ", disabledTypes=" + disabledTypes + "]";
    }
}
