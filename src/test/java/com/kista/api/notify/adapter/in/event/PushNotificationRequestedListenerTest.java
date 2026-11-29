package com.kista.api.notify.adapter.in.event;

import com.kista.api.notify.application.port.output.PushNotificationPort;
import com.kista.shared.kernel.UserPushNotificationRequestedEvent;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class PushNotificationRequestedListenerTest {

    private final PushNotificationPort port = mock(PushNotificationPort.class);
    private final PushNotificationRequestedListener listener = new PushNotificationRequestedListener(port);
    private final UUID userId = UUID.randomUUID();

    @Test
    void 이벤트_필드를_포트에_그대로_전달한다() {
        listener.on(new UserPushNotificationRequestedEvent(userId, "매매 결산", "본문"));

        verify(port).pushIfEnabled(userId, "매매 결산", "본문");
    }

    @Test
    void 포트_예외는_삼켜_발행자에게_전파하지_않는다() {
        doThrow(new IllegalStateException("fcm down")).when(port).pushIfEnabled(userId, "t", "b");

        assertThatCode(() -> listener.on(new UserPushNotificationRequestedEvent(userId, "t", "b")))
                .doesNotThrowAnyException();
    }
}
