package com.kista.api.user.adapter.in.web.dto;

import com.kista.api.user.domain.model.AdminNotificationSettings;
import com.kista.shared.kernel.AdminNotificationType;
import com.kista.shared.kernel.NotificationChannel;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

public record AdminNotificationSettingsResponse(
        @Schema(description = "관리자 알림 수단 (TELEGRAM/FCM/ALL/NONE)", example = "FCM")
        NotificationChannel channel,
        @Schema(description = "관리자 알림 전용 텔레그램 봇 연결 여부", example = "true")
        boolean hasTelegram,
        @Schema(description = "텔레그램 봇 username (null이면 미연결)", example = "kista_admin_bot")
        @Nullable String telegramBotUsername,
        @Schema(description = "종류별 on/off — 모든 종류를 담는다 (예: {\"ERROR\": true})")
        Map<String, Boolean> types,
        @Schema(description = "관리자 알림을 받을 수 있는 관리자가 한 명도 없는지", example = "false")
        boolean noReachableAdmin
) {
    public static AdminNotificationSettingsResponse from(AdminNotificationSettings settings, boolean noReachableAdmin) {
        Map<String, Boolean> types = new LinkedHashMap<>();
        Arrays.stream(AdminNotificationType.values()).forEach(type -> types.put(type.name(), settings.isEnabled(type)));
        return new AdminNotificationSettingsResponse(settings.channel(), settings.hasTelegramBot(),
                settings.telegramBotUsername(), types, noReachableAdmin);
    }
}
