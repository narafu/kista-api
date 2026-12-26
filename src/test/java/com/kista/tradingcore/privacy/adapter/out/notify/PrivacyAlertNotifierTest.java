package com.kista.tradingcore.privacy.adapter.out.notify;

import com.kista.shared.kernel.AdminNotificationType;
import com.kista.shared.kernel.AdminNotificationRequestedEvent;
import com.kista.tradingcore.privacy.application.event.PrivacyAlertRaisedEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

// privacy가 발행하는 PrivacyAlertRaisedEvent가 severity별로 관리자 오류·정보 요청으로 라우팅되는지 검증
@ExtendWith(MockitoExtension.class)
class PrivacyAlertNotifierTest {

    @Mock ApplicationEventPublisher publisher;

    private PrivacyAlertNotifier notifier() {
        return new PrivacyAlertNotifier(publisher);
    }

    @Test
    void blockingSeverity_routesToNotifyError() {
        notifier().onPrivacyAlert(new PrivacyAlertRaisedEvent(PrivacyAlertRaisedEvent.Severity.BLOCKING, "차단 사유"));

        verify(publisher).publishEvent(AdminNotificationRequestedEvent.error("차단 사유"));
    }

    @Test
    void warningSeverity_routesToNotifyInfo() {
        notifier().onPrivacyAlert(new PrivacyAlertRaisedEvent(PrivacyAlertRaisedEvent.Severity.WARNING, "수량 < 1 & 경고"));

        verify(publisher).publishEvent(AdminNotificationRequestedEvent.info(AdminNotificationType.ERROR, "수량 &lt; 1 &amp; 경고"));
    }

    // 롤백 뒤에는 차단 경보만 — 저장되지 않은 기준표의 경고는 의미가 없다
    @Test
    void rolledBack_sendsOnlyBlocking() {
        notifier().onPrivacyAlertRolledBack(new PrivacyAlertRaisedEvent(PrivacyAlertRaisedEvent.Severity.WARNING, "경고 메시지"));
        verifyNoInteractions(publisher);

        notifier().onPrivacyAlertRolledBack(new PrivacyAlertRaisedEvent(PrivacyAlertRaisedEvent.Severity.BLOCKING, "차단 사유"));
        verify(publisher).publishEvent(AdminNotificationRequestedEvent.error("차단 사유"));
    }
}
