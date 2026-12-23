package com.kista.tradingcore.notify.adapter.out.gateway;

import com.kista.tradingcore.account.application.event.ApiKeyExpiringEvent;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

// API 키 만료 알림 — 스케쥴러가 트랜잭션 밖에서 발행하므로 fallbackExecution 필수. 수신 여부는 API_KEY_ALERT 설정이 정한다
@Component
@RequiredArgsConstructor
class ApiKeyExpiryNotifier {

    private final TradingUserNotificationAdapter userNotificationAdapter; // Telegram/FCM 발송
    private final TradingUserProfilePort userProfilePort;                 // ID → 프로필 재조회

    @TransactionalEventListener(fallbackExecution = true)
    public void onApiKeyExpiring(ApiKeyExpiringEvent e) {
        userNotificationAdapter.notifyApiKeyExpiring(TradingUserProfiles.requireProfile(userProfilePort, e.userId()), e);
    }
}
