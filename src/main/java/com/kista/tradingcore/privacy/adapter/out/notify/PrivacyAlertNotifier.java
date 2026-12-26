package com.kista.tradingcore.privacy.adapter.out.notify;

import com.kista.shared.kernel.AdminNotificationType;
import com.kista.shared.kernel.AdminNotificationRequestedEvent;
import com.kista.shared.platform.telegram.TelegramHttpClient;
import com.kista.tradingcore.privacy.application.event.PrivacyAlertRaisedEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

// privacy가 발행하는 FIDA 기준 매매표 검증 경보를 구독해 관리자 알림 발송을 요청한다.
// FIDA 수신은 트랜잭션 밖에서 차단은 발행 뒤 예외를 던지고 경고는 저장 뒤 발행하므로 fallbackExecution=true로 발행 시점에 동기 실행한다.
// 관리자 수동 등록(AdminPrivacyTradeService)은 트랜잭션 안에서 발행하고, 차단이면 예외로 롤백돼 커밋 후 리스너가 돌지 않으므로 롤백 뒤 리스너를 따로 둔다.
@Component
@RequiredArgsConstructor
class PrivacyAlertNotifier {

    private final ApplicationEventPublisher eventPublisher; // 발송 요청(api.notify가 받는다)

    @TransactionalEventListener(fallbackExecution = true)
    public void onPrivacyAlert(PrivacyAlertRaisedEvent event) {
        // BLOCKING은 관리자 오류 채널, WARNING은 정보 채널로 라우팅
        eventPublisher.publishEvent(event.severity() == PrivacyAlertRaisedEvent.Severity.BLOCKING
                ? AdminNotificationRequestedEvent.error(event.message())
                : AdminNotificationRequestedEvent.info(AdminNotificationType.ERROR, TelegramHttpClient.escapeHtml(event.message())));
    }

    // 차단으로 롤백된 등록의 경보 — 저장되지 않은 기준표의 경고(WARNING)는 보내지 않는다
    @TransactionalEventListener(phase = TransactionPhase.AFTER_ROLLBACK)
    public void onPrivacyAlertRolledBack(PrivacyAlertRaisedEvent event) {
        if (event.severity() == PrivacyAlertRaisedEvent.Severity.BLOCKING) onPrivacyAlert(event);
    }
}
