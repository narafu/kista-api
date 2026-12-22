package com.kista.tradingcore.notify.adapter.out.gateway;

import com.kista.tradingcore.privacy.application.event.PrivacyAlertRaisedEvent;
import com.kista.shared.platform.telegram.TelegramHttpClient;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

// privacy가 발행하는 FIDA 기준 매매표 검증 경보를 구독해 TradingNotifyAdapter로 중계한다.
// PrivacyService.executeFidaOrder()가 @Transactional 없이 차단은 발행 뒤 예외를 던지고 경고는 저장 뒤 발행하므로
// fallbackExecution=true로 트랜잭션이 없으면 발행 시점에 동기 실행되게 한다.
@Component
@RequiredArgsConstructor
public class PrivacyAlertNotifier {

    private final TradingNotifyAdapter notifyAdapter;

    @TransactionalEventListener(fallbackExecution = true)
    public void onPrivacyAlert(PrivacyAlertRaisedEvent event) {
        // BLOCKING은 관리자 오류 채널, WARNING은 정보 채널로 라우팅
        if (event.severity() == PrivacyAlertRaisedEvent.Severity.BLOCKING) {
            notifyAdapter.notifyError(new RuntimeException(event.message()));
        } else {
            notifyAdapter.notifyInfo(TelegramHttpClient.escapeHtml(event.message()));
        }
    }
}
