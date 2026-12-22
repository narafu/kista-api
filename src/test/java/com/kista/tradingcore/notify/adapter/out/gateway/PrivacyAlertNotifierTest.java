package com.kista.tradingcore.notify.adapter.out.gateway;

import com.kista.tradingcore.privacy.application.event.PrivacyAlertRaisedEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;

// privacy가 발행하는 PrivacyAlertRaisedEvent가 severity별로 기존 TradingNotifyAdapter 채널로 라우팅되는지 검증
@ExtendWith(MockitoExtension.class)
class PrivacyAlertNotifierTest {

    @Mock TradingNotifyAdapter notifyAdapter;

    private PrivacyAlertNotifier notifier() {
        return new PrivacyAlertNotifier(notifyAdapter);
    }

    @Test
    void blockingSeverity_routesToNotifyError() {
        notifier().onPrivacyAlert(new PrivacyAlertRaisedEvent(PrivacyAlertRaisedEvent.Severity.BLOCKING, "차단 사유"));

        verify(notifyAdapter).notifyError(argThat(e -> "차단 사유".equals(e.getMessage())));
    }

    @Test
    void warningSeverity_routesToNotifyInfo() {
        notifier().onPrivacyAlert(new PrivacyAlertRaisedEvent(PrivacyAlertRaisedEvent.Severity.WARNING, "수량 < 1 & 경고"));

        verify(notifyAdapter).notifyInfo("수량 &lt; 1 &amp; 경고");
    }
}
