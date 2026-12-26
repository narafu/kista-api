package com.kista.api.user.adapter.out.persistence.settings;

import com.kista.api.user.domain.model.AdminNotificationSettings;
import com.kista.shared.kernel.AdminNotificationType;
import com.kista.shared.kernel.NotificationChannel;
import com.kista.shared.platform.crypto.AesStringConverter;
import com.kista.shared.platform.persistence.BaseAuditEntity;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.util.EnumSet;
import java.util.Set;
import java.util.UUID;

@Entity
@Table(name = "admin_notification_settings", schema = "public")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class AdminNotificationSettingsEntity extends BaseAuditEntity {

    @Id
    @Column(columnDefinition = "UUID")
    private UUID userId; // 관리자 식별자 — PK이자 FK (users.id)

    @Enumerated(EnumType.STRING)
    @Column(name = "notification_channel", nullable = false, length = 20)
    private NotificationChannel notificationChannel; // 관리자 알림 수단

    @Convert(converter = AesStringConverter.class)
    @Column(name = "telegram_bot_token", length = 512)
    private String telegramBotToken; // 평문 보유 — DB에는 AES-256 암호문 저장(컨버터)

    @Column(name = "telegram_chat_id", length = 50)
    private String telegramChatId;

    @Column(name = "telegram_bot_username", length = 64)
    private String telegramBotUsername; // 평문 저장 (공개 정보)

    @Column(name = "error_enabled", nullable = false)
    private boolean errorEnabled; // 오류·경보 수신

    @Column(name = "signup_enabled", nullable = false)
    private boolean signupEnabled; // 가입 신청 수신

    @Column(name = "system_enabled", nullable = false)
    private boolean systemEnabled; // 작업·안내 수신

    static AdminNotificationSettingsEntity fromModel(AdminNotificationSettings settings) {
        AdminNotificationSettingsEntity e = new AdminNotificationSettingsEntity();
        e.userId = settings.userId();
        e.notificationChannel = settings.channel();
        e.telegramBotToken = settings.telegramBotToken();
        e.telegramChatId = settings.telegramChatId();
        e.telegramBotUsername = settings.telegramBotUsername();
        e.errorEnabled = settings.isEnabled(AdminNotificationType.ERROR);
        e.signupEnabled = settings.isEnabled(AdminNotificationType.SIGNUP);
        e.systemEnabled = settings.isEnabled(AdminNotificationType.SYSTEM);
        return e;
    }

    AdminNotificationSettings toModel() {
        Set<AdminNotificationType> disabled = EnumSet.noneOf(AdminNotificationType.class);
        if (!errorEnabled) disabled.add(AdminNotificationType.ERROR);
        if (!signupEnabled) disabled.add(AdminNotificationType.SIGNUP);
        if (!systemEnabled) disabled.add(AdminNotificationType.SYSTEM);
        return new AdminNotificationSettings(userId, notificationChannel, telegramBotToken, telegramChatId, telegramBotUsername, disabled);
    }
}
