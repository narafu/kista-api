package com.kista.api.market.adapter.out.notify;

import com.kista.api.market.application.event.FearGreedFetchFailedEvent;
import com.kista.api.notify.application.port.output.NotifyPort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;

// market이 발행하는 공포탐욕 수집 실패 이벤트가 NotifyPort.notifyError로 정확히 라우팅되는지 검증(옛 notify AlertNotifierTest에서 이동)
@ExtendWith(MockitoExtension.class)
class FearGreedAlertNotifierTest {

    @Mock NotifyPort notifyPort;

    @Test
    void onFearGreedFetchFailed_callsNotifyPortWithMessage() {
        new FearGreedAlertNotifier(notifyPort).onFearGreedFetchFailed(new FearGreedFetchFailedEvent("crypto api down"));

        verify(notifyPort).notifyError(argThat(e -> "crypto api down".equals(e.getMessage())));
    }
}
