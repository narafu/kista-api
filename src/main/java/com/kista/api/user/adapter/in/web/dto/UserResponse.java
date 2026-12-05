package com.kista.api.user.adapter.in.web.dto;

import org.jspecify.annotations.Nullable;
import com.kista.api.user.domain.model.User;
import com.kista.shared.kernel.NotificationChannel;
import com.kista.api.user.domain.model.UserSettings;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import com.kista.api.user.domain.model.UserRole;
import com.kista.api.user.domain.model.UserStatus;

public record UserResponse(
        @Schema(description = "사용자 고유 ID", example = "a1b2c3d4-e5f6-7890-abcd-ef1234567890")
        UUID id,
        @Schema(description = "닉네임", example = "홍길동")
        @Nullable String nickname,
        @Schema(description = "계정 상태 (PENDING/ACTIVE/REJECTED)", example = "ACTIVE")
        UserStatus status,
        @Schema(description = "텔레그램 알림 설정 여부", example = "true")
        boolean hasTelegram,
        @Schema(description = "역할 (USER/ADMIN)", example = "USER")
        UserRole role,
        @Schema(description = "텔레그램 봇 username (null이면 미연결)", example = "narafu_kista_bot")
        @Nullable String telegramBotUsername,
        @Schema(description = "알림 채널 (TELEGRAM/FCM/ALL/NONE)", example = "TELEGRAM")
        NotificationChannel notificationChannel,
        @Schema(description = "알림 타입별 on/off (예: {\"TRADING_ALERT\": true})")
        Map<String, Boolean> notificationPrefs,
        @Schema(description = "반려 사유 (REJECTED 상태에서만 의미, null 가능)")
        @Nullable String rejectReason,
        @Schema(description = "자산 등록 폼 운용전략 추천 목록")
        List<String> strategySuggestions,
        @Schema(description = "재신청 가능 시각 (쿨다운 중이면 해제 시각, 아니면 null)")
        @Nullable Instant reapplyAvailableAt
) {
    public static UserResponse from(User user, UserSettings settings, @Nullable Instant reapplyAvailableAt) {
        // notificationPrefs — enum key를 String으로 변환하여 JSON 직렬화
        Map<String, Boolean> prefs = settings.notificationPrefs().entrySet().stream()
                .collect(Collectors.toMap(e -> e.getKey().name(), Map.Entry::getValue));
        // REJECTED가 아니면 잔존 사유값을 노출하지 않도록 마스킹
        String maskedRejectReason = user.status() == UserStatus.REJECTED ? user.rejectReason() : null;
        return new UserResponse(
                user.id(),
                user.nickname(),
                user.status(),
                user.telegramChatId() != null,
                user.role(),
                user.telegramBotUsername(),
                user.notificationChannel(),
                prefs,
                maskedRejectReason,
                settings.strategySuggestions(),
                reapplyAvailableAt
        );
    }
}
