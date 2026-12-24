package com.kista.tradingcore.account.adapter.out.notify;

import com.kista.shared.kernel.ApiKeyExpirySource;
import com.kista.shared.kernel.NotificationType;
import com.kista.shared.kernel.UserNotificationRequestedEvent;
import com.kista.shared.platform.telegram.TelegramHttpClient;
import com.kista.tradingcore.account.application.event.ApiKeyExpiringEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

// API 키 만료 임박·당일 알림 — 스케쥴러가 트랜잭션 밖에서 발행하므로 fallbackExecution 필수. 수신 여부는 API_KEY_ALERT 설정이 정한다
@Component
@RequiredArgsConstructor
class ApiKeyExpiryNotifier {

    private final ApplicationEventPublisher eventPublisher; // 발송 요청(api.notify가 받는다)

    @TransactionalEventListener(fallbackExecution = true)
    public void onApiKeyExpiring(ApiKeyExpiringEvent e) {
        String label = e.broker().getLabel();
        String text;
        if (e.daysLeft() > 0) {
            text = TelegramHttpClient.html("[%s] %s API 키가 %d일 후(%s) 만료됩니다.", e.accountNickname(), label, e.daysLeft(), e.expiresOn());
        } else if (e.daysLeft() == 0) {
            text = TelegramHttpClient.html("[%s] %s API 키가 오늘 만료됩니다. 키를 새로 발급해 교체해 주세요.", e.accountNickname(), label);
        } else { // 만료 당일 점검을 걸러 뒤늦게 보내는 알림
            text = TelegramHttpClient.html("[%s] %s API 키가 만료됐습니다(%s). 키를 새로 발급해 교체해 주세요.", e.accountNickname(), label, e.expiresOn());
        }
        // 증권사가 만료일을 주지 않아 +1년으로 계산한 값이면 사용자가 고칠 수 있음을 안내
        if (e.broker().getApiKeyExpirySource() == ApiKeyExpirySource.ESTIMATED) {
            text += " 실제 만료일과 다르면 계좌 설정에서 고칠 수 있습니다.";
        }
        eventPublisher.publishEvent(new UserNotificationRequestedEvent(e.userId(), NotificationType.API_KEY_ALERT, "API 키 만료", text));
    }
}
