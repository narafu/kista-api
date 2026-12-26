package com.kista.api.user.application.service;

import com.kista.api.support.DomainFixtures;
import com.kista.api.user.application.port.output.AdminNotificationSettingsPort;
import com.kista.api.user.application.port.output.PushDevicePort;
import com.kista.api.user.application.port.output.TelegramBotInfoPort;
import com.kista.api.user.domain.model.AdminNotificationSettings;
import com.kista.api.user.domain.model.User;
import com.kista.api.user.domain.model.UserRole;
import com.kista.api.user.domain.model.UserStatus;
import com.kista.shared.kernel.AdminNotificationType;
import com.kista.shared.kernel.NotificationChannel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.UnaryOperator;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminNotificationSettingsServiceTest {

    private static final UUID ADMIN = UUID.randomUUID();
    private static final AdminNotificationSettings DEFAULTS = AdminNotificationSettings.defaultFor(ADMIN);
    private static final AdminNotificationSettings LINKED = DEFAULTS.withTelegram("token", "chat", "bot");

    @Mock AdminNotificationSettingsPort settingsPort;
    @Mock TelegramBotInfoPort telegramBotInfoPort;
    @Mock PushDevicePort pushDevicePort;

    @InjectMocks AdminNotificationSettingsService service;

    @Test
    void 봇_검증에_실패하면_기존_연결을_그대로_둔다() {
        when(telegramBotInfoPort.getUsername("bad")).thenThrow(new IllegalArgumentException("유효하지 않은 Bot Token입니다."));

        assertThatThrownBy(() -> service.updateTelegram(ADMIN, "bad", "chat")).isInstanceOf(IllegalArgumentException.class);

        verifyNoInteractions(settingsPort);
    }

    @Test
    void 봇을_연결하면_수단에_텔레그램을_더해_저장한다() {
        when(telegramBotInfoPort.getUsername("token")).thenReturn("bot");

        service.updateTelegram(ADMIN, "token", "chat");

        assertThat(savedFrom(DEFAULTS)).isEqualTo(LINKED);
    }

    @Test
    void 봇을_해제하면_수단에서_텔레그램을_뺀다() {
        service.removeTelegram(ADMIN);
        assertThat(savedFrom(LINKED)).isEqualTo(DEFAULTS);
    }

    @Test
    void 수단을_바꾼다() {
        service.updateChannel(ADMIN, NotificationChannel.NONE);
        assertThat(savedFrom(LINKED).channel()).isEqualTo(NotificationChannel.NONE);
    }

    @Test
    void 종류를_끈다() {
        service.updateType(ADMIN, AdminNotificationType.SYSTEM, false);
        assertThat(savedFrom(LINKED).disabledTypes()).containsExactly(AdminNotificationType.SYSTEM);
    }

    @Test
    void 받을_수_있는_관리자가_없으면_noReachableAdmin이다() {
        AdminNotificationSettings telegramOnly = LINKED.withChannel(NotificationChannel.TELEGRAM);
        AdminNotificationSettings allTypesOff = DEFAULTS;
        for (AdminNotificationType type : AdminNotificationType.values()) allTypesOff = allTypesOff.withType(type, false);

        assertThat(noReachable(false)).as("활성 관리자 없음").isTrue();
        assertThat(noReachable(true, DEFAULTS.withChannel(NotificationChannel.NONE))).as("모두 끔").isTrue();
        assertThat(noReachable(false, DEFAULTS)).as("푸시인데 기기 없음").isTrue();
        assertThat(noReachable(true, DEFAULTS)).as("푸시이고 기기 있음").isFalse();
        assertThat(noReachable(false, telegramOnly)).as("봇 연결").isFalse();
        assertThat(noReachable(true, allTypesOff)).as("모든 종류 끔").isTrue();
        assertThat(noReachable(false, DEFAULTS.withChannel(NotificationChannel.NONE), telegramOnly)).as("한 명이라도 받으면").isFalse();
    }

    @ParameterizedTest
    @CsvSource({
            "NONE, ADMIN, FCM, true",
            "FCM, ADMIN, NONE, true",
            "NONE, ADMIN, TELEGRAM, false",
            "FCM, USER, , true",
            "NONE, USER, , false"
    })
    void pushEnabled는_개인이나_관리자_수단_중_하나라도_푸시면_참이다(NotificationChannel personal, UserRole role,
                                                       NotificationChannel admin, boolean expected) {
        User user = DomainFixtures.userWithStatus(ADMIN, UserStatus.ACTIVE, role, personal, null);
        if (admin != null) lenient().when(settingsPort.findOrDefault(ADMIN)).thenReturn(LINKED.withChannel(admin));

        assertThat(service.pushEnabled(user)).isEqualTo(expected);
        if (role == UserRole.USER) verifyNoInteractions(settingsPort); // 일반 회원의 /me에 조회를 더하지 않는다
    }

    private boolean noReachable(boolean hasDevice, AdminNotificationSettings... admins) {
        when(settingsPort.findActiveAdmins()).thenReturn(List.of(admins));
        lenient().when(pushDevicePort.findUserIdsWithDevice(any())).thenReturn(hasDevice ? Set.of(ADMIN) : Set.of());
        return service.noReachableAdmin();
    }

    // 저장에 넘긴 변경 함수를 before에 적용한 결과
    @SuppressWarnings("unchecked")
    private AdminNotificationSettings savedFrom(AdminNotificationSettings before) {
        ArgumentCaptor<UnaryOperator<AdminNotificationSettings>> change = ArgumentCaptor.forClass(UnaryOperator.class);
        verify(settingsPort).update(eq(ADMIN), change.capture());
        return change.getValue().apply(before);
    }
}
