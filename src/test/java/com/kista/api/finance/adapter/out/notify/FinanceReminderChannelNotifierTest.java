package com.kista.api.finance.adapter.out.notify;

import com.kista.api.finance.application.event.FinanceRegistrationReminderDueEvent;
import com.kista.api.notify.adapter.out.gateway.UserChannelNotifier;
import com.kista.api.notify.adapter.out.gateway.UserPushNotificationAdapter;
import com.kista.api.support.DomainFixtures;
import com.kista.api.user.application.port.output.UserPort;
import com.kista.api.user.application.port.output.UserSettingsPort;
import com.kista.api.user.domain.model.User;
import com.kista.api.user.domain.model.UserSettings;
import com.kista.shared.kernel.NotificationChannel;
import com.kista.shared.kernel.NotificationType;
import com.kista.shared.platform.telegram.TelegramHttpClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Optional;
import java.util.UUID;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FinanceReminderChannelNotifierTest {

    @Mock UserChannelNotifier userChannelNotifier;

    @Test
    void 리마인더_이벤트를_FINANCE_REMINDER_유형으로_공용_라우터에_위임한다() {
        UUID userId = UUID.randomUUID();

        new FinanceReminderChannelNotifier(userChannelNotifier)
                .onReminderDue(new FinanceRegistrationReminderDueEvent(userId, "제목", "📒 본문"));

        verify(userChannelNotifier).notify(userId, NotificationType.FINANCE_REMINDER, "제목", "📒 본문");
    }

    // 특성화 테스트(옛 notify NotificationMessageSnapshotTest에서 05 R5로 이동) — 문구가 어색해 보여도 고치지 않는다.
    // 제목·본문 조립은 FinanceRegistrationReminderNotifierTest가 전체 일치로 고정하고, 여기서는 같은 문자열을 채널 라우팅에 통과시킨다.
    @Test
    @DisplayName("FinanceRegistrationReminderDueEvent — 가계부 등록 리마인더, 텔레그램 본문과 FCM 제목·본문")
    void financeReminder() {
        UUID userId = UUID.fromString("00000000-0000-0000-0000-000000000001");
        UserPort userPort = mock(UserPort.class);
        UserSettingsPort settingsPort = mock(UserSettingsPort.class);
        TelegramHttpClient http = mock(TelegramHttpClient.class);
        UserPushNotificationAdapter push = mock(UserPushNotificationAdapter.class);
        User user = DomainFixtures.activeUser(userId, NotificationChannel.ALL).withTelegram("user-tok", "user-chat", null);
        when(userPort.findById(userId)).thenReturn(Optional.of(user));
        when(settingsPort.findOrDefault(userId)).thenReturn(UserSettings.defaultFor(userId));

        new FinanceReminderChannelNotifier(new UserChannelNotifier(userPort, settingsPort, http, push))
                .onReminderDue(new FinanceRegistrationReminderDueEvent(userId,
                        "가계부 등록을 아직 안 하셨어요", "📒 8월 가계부(자산·수입·소비·저축) 등록이 아직 없어요. 지금 등록해보세요."));

        verify(http).sendMessage("user-chat", "📒 8월 가계부(자산·수입·소비·저축) 등록이 아직 없어요. 지금 등록해보세요.", "user-tok");
        verify(push).pushIfEnabled(userId, "가계부 등록을 아직 안 하셨어요",
                "📒 8월 가계부(자산·수입·소비·저축) 등록이 아직 없어요. 지금 등록해보세요.");
    }
}
