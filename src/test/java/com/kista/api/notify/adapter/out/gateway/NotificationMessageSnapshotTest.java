package com.kista.api.notify.adapter.out.gateway;

import com.google.firebase.messaging.BatchResponse;
import com.google.firebase.messaging.FirebaseMessaging;
import com.google.firebase.messaging.MulticastMessage;
import com.google.firebase.messaging.Notification;
import com.kista.api.notify.application.port.output.FcmDeviceTokenPort;
import com.kista.api.notify.domain.model.NotificationRecipient;
import com.kista.shared.kernel.NotificationChannel;
import com.kista.shared.platform.telegram.TelegramHttpClient;
import com.kista.shared.platform.telegram.TelegramProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// 특성화(characterization) 테스트 — 문구 조립기 리팩토링 전 "지금 코드가 내는 최종 문자열"을 고정한다.
// 문구가 어색해 보여도 고치지 않는다. 관리자 전용 알림(신규 가입 신청·자동 승인·스케쥴러·오류)은 대상이 아니다.
// 가계부 리마인더의 채널 라우팅 특성화는 05 R5에서 리스너와 함께 finance FinanceReminderChannelNotifierTest로 옮겼다.
class NotificationMessageSnapshotTest {

    static final UUID USER_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    static final NotificationRecipient APPROVED_USER =
            new NotificationRecipient(USER_ID, "닉네임", NotificationChannel.ALL, "user-tok", "user-chat");

    private static NotificationRecipient rejected() {
        return new NotificationRecipient(USER_ID, "닉네임", NotificationChannel.ALL, "user-tok", "user-chat");
    }

    // ── 텔레그램 사용자 봇 (TelegramUserNotificationAdapter) ──

    private String telegramText(java.util.function.Consumer<TelegramUserNotificationAdapter> call) {
        TelegramHttpClient http = mock(TelegramHttpClient.class);
        call.accept(new TelegramUserNotificationAdapter(http, new TelegramProperties("admin-token", "admin-chat", "webhook-secret")));
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(http).sendMessage(eq("user-chat"), text.capture(), eq("user-tok"));
        return text.getValue();
    }

    @Test
    @DisplayName("UserApprovedEvent → notifyApproved — 텔레그램 가입 승인")
    void telegramApproved() {
        assertThat(telegramText(a -> a.notifyApproved(APPROVED_USER))).isEqualTo("✅ 가입이 승인되었습니다.");
    }

    @Test
    @DisplayName("UserRejectedEvent → notifyRejected — 텔레그램 가입 거절")
    void telegramRejected() {
        assertThat(telegramText(a -> a.notifyRejected(rejected()))).isEqualTo("❌ 가입 신청이 거절되었습니다.");
    }

    // ── FCM (FcmAdapter) — 제목·본문은 Notification 내부 필드라 리플렉션으로 읽는다 ──

    private String[] fcmTitleAndBody(java.util.function.Consumer<FcmAdapter> call) throws Exception {
        FcmDeviceTokenPort tokens = mock(FcmDeviceTokenPort.class);
        when(tokens.findTokensByUserId(USER_ID)).thenReturn(List.of("t1"));
        FirebaseMessaging firebase = mock(FirebaseMessaging.class);
        BatchResponse response = mock(BatchResponse.class);
        when(response.getResponses()).thenReturn(List.of());
        when(firebase.sendEachForMulticast(any(MulticastMessage.class))).thenReturn(response);
        call.accept(new FcmAdapter(tokens, Optional.of(firebase)));
        ArgumentCaptor<MulticastMessage> message = ArgumentCaptor.forClass(MulticastMessage.class);
        verify(firebase).sendEachForMulticast(message.capture());
        Notification notification = (Notification) field(message.getValue(), "notification");
        return new String[]{(String) field(notification, "title"), (String) field(notification, "body")};
    }

    private static Object field(Object target, String name) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    @Test
    @DisplayName("UserApprovedEvent → notifyApproved — FCM 가입 승인")
    void fcmApproved() throws Exception {
        assertThat(fcmTitleAndBody(a -> a.notifyApproved(APPROVED_USER)))
                .containsExactly("KISTA 알림", "✅ 가입이 승인되었습니다.");
    }

    @Test
    @DisplayName("UserRejectedEvent → notifyRejected — FCM 가입 거절")
    void fcmRejected() throws Exception {
        assertThat(fcmTitleAndBody(a -> a.notifyRejected(rejected())))
                .containsExactly("KISTA 알림", "❌ 가입이 거절되었습니다.");
    }
}
