package com.kista.shared.platform.internalapi;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class InternalApiUnreachableTest {

    @Test
    void 연결_거부는_InternalApiUnreachableException() throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0)) {
            port = s.getLocalPort();
        }
        RestClient client = new InternalApiClientConfig()
                .internalApiRestClient(new InternalApiProperties("http://localhost:" + port, "t"));

        assertThatThrownBy(() -> client.get().uri("/api/internal/x").retrieve().toBodilessEntity())
                .isInstanceOf(InternalApiUnreachableException.class)
                .isInstanceOf(ResourceAccessException.class);
    }

    @Test
    void 연결_단계_외_IOException은_그대로_전달된다() {
        ClientHttpRequestInterceptor interceptor = InternalApiClientConfig.unreachableInterceptor();
        var request = new MockClientHttpRequest(HttpMethod.GET, URI.create("http://worker/api/internal/x"));

        assertThatThrownBy(() -> interceptor.intercept(request, new byte[0], (r, b) -> {
            throw new SocketTimeoutException("read timed out");
        })).isInstanceOf(SocketTimeoutException.class);
    }

    @Test
    void 응답은_503_ENGINE_RESTARTING_Retry_After_30이고_오류_보고가_없다() {
        var ex = new InternalApiUnreachableException("내부 API 연결 실패: /x", new java.net.ConnectException("refused"));
        var responder = new InternalApiClientConfig().internalApiProblemDetails()
                .responders().get(InternalApiUnreachableException.class);

        var response = responder.respond(ex, e -> { throw new AssertionError("보고되면 안 된다"); });

        assertThat(response.getStatusCode().value()).isEqualTo(503);
        assertThat(response.getHeaders().getFirst("Retry-After")).isEqualTo("30");
        assertThat(response.getHeaders().getContentType().toString()).isEqualTo("application/problem+json");
        assertThat(response.getBody().getTitle()).isEqualTo("Engine Restarting");
        assertThat(response.getBody().getDetail()).isEqualTo("매매 서버를 재시작하는 중입니다. 잠시 후 다시 시도해 주세요.");
        assertThat(response.getBody().getProperties()).containsEntry("code", "ENGINE_RESTARTING");
    }
}
