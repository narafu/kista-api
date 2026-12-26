package com.kista.api.user.domain.model;

import com.kista.shared.kernel.AdminNotificationType;
import com.kista.shared.kernel.NotificationChannel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AdminNotificationSettingsTest {

    private final AdminNotificationSettings defaults = AdminNotificationSettings.defaultFor(UUID.randomUUID());

    @Test
    void 기본값은_푸시이고_모든_종류가_켜져_있다() {
        assertThat(defaults.channel()).isEqualTo(NotificationChannel.FCM);
        assertThat(AdminNotificationType.values()).allMatch(defaults::isEnabled);
        assertThat(defaults.isOff()).isFalse();
    }

    @Test
    void 봇을_연결하면_텔레그램을_더하고_해제하면_뺀다() {
        AdminNotificationSettings linked = defaults.withTelegram("token", "chat", "bot");
        assertThat(linked.channel()).isEqualTo(NotificationChannel.ALL);
        assertThat(linked.hasTelegramBot()).isTrue();

        AdminNotificationSettings unlinked = linked.withoutTelegram();
        assertThat(unlinked).isEqualTo(defaults);
        assertThat(unlinked.hasTelegramBot()).isFalse();
    }

    @ParameterizedTest
    @EnumSource(value = NotificationChannel.class, names = {"TELEGRAM", "ALL"})
    void 봇_없이_텔레그램을_고르면_거절한다(NotificationChannel channel) {
        assertThatThrownBy(() -> defaults.withChannel(channel))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("텔레그램 봇을 먼저 연결해야 합니다.");
        assertThat(defaults.withTelegram("token", "chat", "bot").withChannel(channel).channel()).isEqualTo(channel);
    }

    @Test
    void 수단을_끄거나_모든_종류를_끄면_꺼진_상태다() {
        assertThat(defaults.withChannel(NotificationChannel.NONE).isOff()).isTrue();

        AdminNotificationSettings oneOff = defaults.withType(AdminNotificationType.SYSTEM, false);
        assertThat(oneOff.isEnabled(AdminNotificationType.SYSTEM)).isFalse();
        assertThat(oneOff.isOff()).isFalse();

        AdminNotificationSettings allOff = oneOff.withType(AdminNotificationType.ERROR, false)
                .withType(AdminNotificationType.SIGNUP, false);
        assertThat(allOff.isOff()).isTrue();
        assertThat(allOff.withType(AdminNotificationType.ERROR, true).isOff()).isFalse();
    }

    @Test
    void toString에_봇_토큰과_채팅_ID가_없다() {
        assertThat(defaults.withTelegram("secret-token", "secret-chat", "bot").toString())
                .doesNotContain("secret-token", "secret-chat");
    }
}
