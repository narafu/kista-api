package com.kista.api.ops.adapter.in.event;

import com.kista.api.ops.adapter.out.persistence.audit.AppErrorLogStore;
import com.kista.shared.kernel.AppErrorRaisedEvent;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class AppErrorRaisedListenerTest {

    @Mock AppErrorLogStore appErrorLogStore;
    private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
    private AppErrorRaisedListener listener;

    @BeforeEach
    void setUp() {
        listener = new AppErrorRaisedListener(appErrorLogStore, registry);
    }

    @Test
    void on_savesEventFieldsThroughFourArgPort() {
        var event = new AppErrorRaisedEvent("IllegalStateException", "boom", "at foo()", Map.of("caller", "GlobalExceptionHandler"));

        listener.on(event);

        verify(appErrorLogStore).save("IllegalStateException", "boom", "at foo()", Map.of("caller", "GlobalExceptionHandler"));
    }

    @Test
    void 알려진_발행_지점과_unknown은_기동_때_0으로_등록된다() {
        for (String caller : Stream.concat(AppErrorRaisedListener.KNOWN_CALLERS.stream(), Stream.of("unknown")).toList()) {
            assertThat(count(caller)).isZero();
        }
    }

    @Test
    void 저장이_실패해도_발행_지점별로_센다() {
        doThrow(new IllegalStateException("DB down")).when(appErrorLogStore).save(any(), any(), any(), any());

        assertThatThrownBy(() -> listener.on(new AppErrorRaisedEvent("E", "m", "s", Map.of("caller", "TelegramAdapter"))))
                .isInstanceOf(IllegalStateException.class);

        assertThat(count("TelegramAdapter")).isEqualTo(1);
    }

    @Test
    void 발행_지점이_없으면_unknown으로_센다() {
        listener.on(new AppErrorRaisedEvent("E", "m", "s", Map.of()));

        assertThat(count("unknown")).isEqualTo(1);
    }

    // 리스너는 다른 모듈의 비공개 클래스를 참조하지 못해 이름을 문자열로 적는다 — 이름이 바뀌면 여기서 걸린다
    @Test
    void 알려진_발행_지점_이름은_실제_클래스와_같다() throws ClassNotFoundException {
        List<String> actual = List.of(
                Class.forName("com.kista.api.notify.adapter.out.gateway.TelegramAdapter").getSimpleName(),
                Class.forName("com.kista.tradingcore.notify.adapter.out.gateway.TradingNotifyAdapter").getSimpleName(),
                Class.forName("com.kista.api.app.ApiExceptionReporter").getSimpleName());

        assertThat(AppErrorRaisedListener.KNOWN_CALLERS).containsExactlyInAnyOrderElementsOf(actual);
    }

    private double count(String caller) {
        return registry.get(AppErrorRaisedListener.METRIC).tag("caller", caller).counter().count();
    }
}
