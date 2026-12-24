package com.kista.tradingcore.account.adapter.out.notify;

import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.NotificationType;
import com.kista.shared.kernel.UserNotificationRequestedEvent;
import com.kista.shared.platform.telegram.TelegramHttpClient;
import com.kista.tradingcore.account.application.event.ApiKeyExpiringEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

// API 키 만료 알림의 유형·제목·본문을 고정한다
class ApiKeyExpiryNotifierTest {

    static final UUID USER_ID = UUID.randomUUID();
    static final String NICK = "내 <계좌> & 1"; // HTML 이스케이프가 드러나는 닉네임

    final ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    final ApiKeyExpiryNotifier notifier = new ApiKeyExpiryNotifier(publisher);

    // 텔레그램 HTML 본문과 FCM 제목·평문 본문을 함께 단언한다
    private void assertSent(NotificationType type, String telegramHtml, String fcmTitle, String fcmBody) {
        ArgumentCaptor<Object> event = ArgumentCaptor.forClass(Object.class);
        verify(publisher).publishEvent(event.capture());
        assertThat(event.getValue()).isEqualTo(new UserNotificationRequestedEvent(USER_ID, type, fcmTitle, telegramHtml));
        assertThat(TelegramHttpClient.toPlainText(telegramHtml)).isEqualTo(fcmBody);
    }

    @Test
    @DisplayName("N일 후 만료, +1년 만료일 브로커(Toss)는 수정 안내 추가")
    void notifyApiKeyExpiringDaysLeftEstimated() {
        notifier.onApiKeyExpiring(expiring(Broker.TOSS, 7));
        assertSent(NotificationType.API_KEY_ALERT, "[내 &lt;계좌&gt; &amp; 1] 토스증권 API 키가 7일 후(2026-11-30) 만료됩니다. 실제 만료일과 다르면 계좌 설정에서 고칠 수 있습니다.",
                "API 키 만료",
                "[내 <계좌> & 1] 토스증권 API 키가 7일 후(2026-11-30) 만료됩니다. 실제 만료일과 다르면 계좌 설정에서 고칠 수 있습니다.");
    }

    @Test
    @DisplayName("오늘 만료 + +1년 만료일 브로커(TOSS)")
    void notifyApiKeyExpiringTodayEstimated() {
        notifier.onApiKeyExpiring(expiring(Broker.TOSS, 0));
        assertSent(NotificationType.API_KEY_ALERT, "[내 &lt;계좌&gt; &amp; 1] 토스증권 API 키가 오늘 만료됩니다. 키를 새로 발급해 교체해 주세요. 실제 만료일과 다르면 계좌 설정에서 고칠 수 있습니다.",
                "API 키 만료",
                "[내 <계좌> & 1] 토스증권 API 키가 오늘 만료됩니다. 키를 새로 발급해 교체해 주세요. 실제 만료일과 다르면 계좌 설정에서 고칠 수 있습니다.");
    }

    @Test
    @DisplayName("만료일을 추정하지 않는 브로커는 수정 안내가 없다")
    void apiKeyExpiringWithoutEditHint() {
        notifier.onApiKeyExpiring(expiring(Broker.MOCK, 7));
        assertSent(NotificationType.API_KEY_ALERT, "[내 &lt;계좌&gt; &amp; 1] 모의계좌 API 키가 7일 후(2026-11-30) 만료됩니다.",
                "API 키 만료", "[내 <계좌> & 1] 모의계좌 API 키가 7일 후(2026-11-30) 만료됩니다.");
    }

    // 만료 당일 점검을 걸러 다음 날 보내는 알림
    @Test
    @DisplayName("이미 만료됨")
    void apiKeyAlreadyExpired() {
        notifier.onApiKeyExpiring(expiring(Broker.MOCK, -1));
        assertSent(NotificationType.API_KEY_ALERT, "[내 &lt;계좌&gt; &amp; 1] 모의계좌 API 키가 만료됐습니다(2026-11-30). 키를 새로 발급해 교체해 주세요.",
                "API 키 만료", "[내 <계좌> & 1] 모의계좌 API 키가 만료됐습니다(2026-11-30). 키를 새로 발급해 교체해 주세요.");
    }

    private static ApiKeyExpiringEvent expiring(Broker broker, int daysLeft) {
        return new ApiKeyExpiringEvent(USER_ID, UUID.randomUUID(), NICK, broker, LocalDate.of(2026, 11, 30), daysLeft);
    }
}
