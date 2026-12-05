package com.kista.api.user.application.service;

import com.kista.api.support.DomainFixtures;
import com.kista.api.user.application.port.output.UserPort;
import com.kista.api.user.application.port.output.UserSettingsPort;
import com.kista.api.user.domain.model.UserSettings;
import com.kista.shared.kernel.NotificationChannel;
import com.kista.shared.kernel.NotificationType;
import com.kista.api.user.domain.model.UserStatus;
import com.kista.tradingcore.trading.domain.model.TradingUserProfile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class TradingUserProfileServiceTest {

    @Mock UserPort userPort;
    @Mock UserSettingsPort userSettingsPort;
    @InjectMocks TradingUserProfileService service;

    private final UUID userId = UUID.randomUUID();

    @Test
    void findByUserId_원본_사용자와_설정으로_프로필을_조립한다() {
        when(userPort.findById(userId)).thenReturn(Optional.of(DomainFixtures.telegramUser(userId, "bot", "chat")));
        when(userSettingsPort.findOrDefault(userId)).thenReturn(
                new UserSettings(userId, Map.of(NotificationType.TRADING_ALERT, false), UserSettings.DEFAULT_STRATEGY_SUGGESTIONS));

        TradingUserProfile profile = service.findByUserId(userId).orElseThrow();

        assertThat(profile.userId()).isEqualTo(userId);
        assertThat(profile.telegramBotToken()).isEqualTo("bot");
        assertThat(profile.chatId()).isEqualTo("chat");
        assertThat(profile.isNotificationEnabled(NotificationType.TRADING_ALERT)).isFalse();
        assertThat(profile.isNotificationEnabled(NotificationType.MARKET_ALERT)).isTrue(); // 미설정 기본 활성
    }

    @Test
    void findByUserId_없는_사용자는_empty다() {
        when(userPort.findById(userId)).thenReturn(Optional.empty());

        assertThat(service.findByUserId(userId)).isEmpty();
    }

    @Test
    void findByUserId_설정이_없으면_기본값으로_채우고_알림_채널은_사용자_원본을_따른다() {
        when(userPort.findById(userId)).thenReturn(Optional.of(DomainFixtures.activeUser(userId, NotificationChannel.FCM)));
        when(userSettingsPort.findOrDefault(userId)).thenReturn(UserSettings.defaultFor(userId));

        TradingUserProfile profile = service.findByUserId(userId).orElseThrow();

        assertThat(profile.notificationChannel()).isEqualTo(NotificationChannel.FCM);
        assertThat(profile.notificationPrefs()).isEmpty();
    }

    @Test
    void findAllByUserIds_없는_사용자는_결과에서_빠진다() {
        UUID missing = UUID.randomUUID();
        when(userSettingsPort.findOrDefaultByUserIds(List.of(userId, missing)))
                .thenReturn(Map.of(userId, UserSettings.defaultFor(userId), missing, UserSettings.defaultFor(missing)));
        when(userPort.findById(userId)).thenReturn(Optional.of(DomainFixtures.activeUser(userId, NotificationChannel.NONE)));
        when(userPort.findById(missing)).thenReturn(Optional.empty());

        assertThat(service.findAllByUserIds(List.of(userId, missing))).containsOnlyKeys(userId);
    }

    @Test
    void findAllActive는_ACTIVE_사용자만_조회한다() {
        when(userPort.findAllByStatus(UserStatus.ACTIVE))
                .thenReturn(List.of(DomainFixtures.activeUser(userId, NotificationChannel.ALL)));
        when(userSettingsPort.findOrDefaultByUserIds(List.of(userId))).thenReturn(Map.of(userId, UserSettings.defaultFor(userId)));

        assertThat(service.findAllActive()).extracting(TradingUserProfile::userId).containsExactly(userId);
    }

    @Test
    void findActiveUserIds는_ACTIVE_id_목록을_위임한다() {
        when(userPort.findIdsByStatus(UserStatus.ACTIVE)).thenReturn(List.of(userId));

        assertThat(service.findActiveUserIds()).containsExactly(userId);
    }
}
