package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.kernel.NotificationType;

import java.util.Map;
import java.util.UUID;
import org.springframework.modulith.NamedInterface;

// trading이 필요로 하는 사용자 id와 유형별 수신 설정만 담은 투영 — user.domain.model.User/UserSettings 전체를 참조하지 않기 위한 포트 역전
@NamedInterface("api")
public record TradingUserProfile(
        UUID userId,
        Map<NotificationType, Boolean> notificationPrefs // UserSettings.notificationPrefs와 동일 shape
) {
    // 미설정 시 기본 활성 — UserSettings.isNotificationEnabled()와 동일 규칙
    public boolean isNotificationEnabled(NotificationType type) {
        return notificationPrefs.getOrDefault(type, true);
    }
}
