package com.kista.api.ops.adapter.in.event;

import com.kista.api.ops.adapter.out.persistence.audit.AppErrorLogStore;
import com.kista.shared.kernel.AppErrorRaisedEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;

import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class AppErrorRaisedListenerTest {

    @Mock AppErrorLogStore appErrorLogStore;
    @InjectMocks AppErrorRaisedListener listener;

    @Test
    void on_savesEventFieldsThroughFourArgPort() {
        var event = new AppErrorRaisedEvent("IllegalStateException", "boom", "at foo()", Map.of("caller", "GlobalExceptionHandler"));

        listener.on(event);

        verify(appErrorLogStore).save("IllegalStateException", "boom", "at foo()", Map.of("caller", "GlobalExceptionHandler"));
    }
}
