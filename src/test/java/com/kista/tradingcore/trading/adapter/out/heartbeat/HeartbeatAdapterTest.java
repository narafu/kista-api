package com.kista.tradingcore.trading.adapter.out.heartbeat;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Answers;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.client.RestClient;
import org.slf4j.LoggerFactory;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClientException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class HeartbeatAdapterTest {

    @Mock(answer = Answers.RETURNS_DEEP_STUBS)
    RestClient heartbeatRestClient;

    @Test
    void pingOpen_urlSet_sendsGet() {
        HeartbeatAdapter adapter = new HeartbeatAdapter(heartbeatRestClient,
                new HeartbeatProperties("https://hc-ping.com/open-uuid", "https://hc-ping.com/close-uuid"));
        adapter.pingOpen();

        ArgumentCaptor<String> urlCaptor = ArgumentCaptor.forClass(String.class);
        verify(heartbeatRestClient.get()).uri(urlCaptor.capture());
        assertThat(urlCaptor.getValue()).isEqualTo("https://hc-ping.com/open-uuid");
    }

    @Test
    void pingClose_urlBlank_skipsWithoutCall() {
        HeartbeatAdapter adapter = new HeartbeatAdapter(heartbeatRestClient, new HeartbeatProperties("", ""));
        adapter.pingClose();
        verifyNoInteractions(heartbeatRestClient);
    }

    @Test
    void ping_httpFailure_swallowedNotThrown() {
        // 핑 실패가 매매 흐름을 깨면 안 됨 — 로그만 남기고 삼킴
        HeartbeatAdapter adapter = new HeartbeatAdapter(heartbeatRestClient,
                new HeartbeatProperties("https://hc-ping.com/open-uuid", null));
        when(heartbeatRestClient.get().uri(anyString()).retrieve().body(String.class))
                .thenThrow(new RestClientException("timeout"));
        assertThatCode(adapter::pingOpen).doesNotThrowAnyException();
    }

    @Test
    void ping_failureLogDoesNotContainUrl() {
        // 핑 URL을 알면 누구나 정상 신호를 보낼 수 있다 — Spring I/O 예외 메시지에는 요청 URL이 들어간다
        Logger logger = (Logger) LoggerFactory.getLogger(HeartbeatAdapter.class);
        ListAppender<ILoggingEvent> logs = new ListAppender<>();
        logs.start();
        logger.addAppender(logs);
        HeartbeatAdapter adapter = new HeartbeatAdapter(heartbeatRestClient,
                new HeartbeatProperties(null, "https://hc-ping.com/secret-uuid"));
        when(heartbeatRestClient.get().uri(anyString()).retrieve().body(String.class))
                .thenThrow(new ResourceAccessException("I/O error on GET request for \"https://hc-ping.com/secret-uuid\": timeout"));
        try {
            adapter.pingClose();
        } finally {
            logger.detachAppender(logs);
        }
        assertThat(logs.list).extracting(ILoggingEvent::getFormattedMessage)
                .contains("heartbeat close 핑 실패: ResourceAccessException")
                .noneMatch(m -> m.contains("secret-uuid"));
    }
}
