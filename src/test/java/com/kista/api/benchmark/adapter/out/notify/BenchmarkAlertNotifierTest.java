package com.kista.api.benchmark.adapter.out.notify;

import com.kista.api.benchmark.application.event.BenchmarkAlertRaisedEvent;
import com.kista.api.notify.application.port.output.NotifyPort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;

// benchmark가 발행하는 KB Land 수집 알림 이벤트가 NotifyPort.notifyError로 정확히 라우팅되는지 검증(옛 notify AlertNotifierTest에서 이동)
@ExtendWith(MockitoExtension.class)
class BenchmarkAlertNotifierTest {

    @Mock NotifyPort notifyPort;

    @Test
    void onBenchmarkAlertRaised_callsNotifyPortWithMessage() {
        new BenchmarkAlertNotifier(notifyPort).onBenchmarkAlertRaised(new BenchmarkAlertRaisedEvent("kbland api down"));

        verify(notifyPort).notifyError(argThat(e -> "kbland api down".equals(e.getMessage())));
    }
}
