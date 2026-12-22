package com.kista.shared.platform.telegram;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class TelegramHttpClientTest {

    MockRestServiceServer server;
    TelegramHttpClient client;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        client = new TelegramHttpClient(builder.build());
    }

    @Test
    void sendMessage_텔레그램_sendMessage_엔드포인트로_전송한다() {
        server.expect(requestTo("https://api.telegram.org/bottok/sendMessage"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"chat_id\":\"c1\"")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"text\":\"hi\"")))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        client.sendMessage("c1", "hi", "tok");

        server.verify();
    }

    @Test
    void 접두사가_있으면_sendMessage_본문_앞에_붙인다() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        TelegramHttpClient local = new TelegramHttpClient(builder.build(), TelegramHttpClient.LOCAL_PREFIX);
        server.expect(requestTo("https://api.telegram.org/bottok/sendMessage"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"text\":\"[LOCAL] hi\"")))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        local.sendMessage("c1", "hi", "tok");

        server.verify();
    }

    @Test
    void sendMessage_빈_토큰이면_호출하지_않는다() {
        client.sendMessage("c1", "hi", " ");

        server.verify(); // 기대 요청 0건 — 호출이 있었다면 실패
    }

    @Test
    void 전송_실패는_예외를_삼킨다() {
        server.expect(requestTo("https://api.telegram.org/bottok/sendMessage")).andRespond(withServerError());

        client.sendMessage("c1", "hi", "tok"); // 예외 전파 없음

        server.verify();
    }

    @Test
    void getBotUsername_성공_시_username을_반환한다() {
        server.expect(requestTo("https://api.telegram.org/bottok/getMe"))
                .andRespond(withSuccess("{\"ok\":true,\"result\":{\"username\":\"kista_bot\"}}", MediaType.APPLICATION_JSON));

        assertThat(client.getBotUsername("tok")).isEqualTo("kista_bot");
    }

    @Test
    void getBotUsername_ok가_아니면_IllegalArgumentException() {
        server.expect(requestTo("https://api.telegram.org/bottok/getMe"))
                .andRespond(withSuccess("{\"ok\":false}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.getBotUsername("tok"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("유효하지 않은 Bot Token입니다");
    }

    @Test
    void getBotUsername_HTTP_오류는_IllegalArgumentException으로_변환한다() {
        server.expect(requestTo("https://api.telegram.org/bottok/getMe")).andRespond(withServerError());

        assertThatThrownBy(() -> client.getBotUsername("tok"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("유효하지 않은 Bot Token입니다: ");
    }

    @Test
    void getBotUsername_예외_메시지의_봇_토큰을_마스킹한다() {
        String token = "123456:SECRET-token";
        // 전송 계층 I/O 오류 — Spring이 요청 URL(토큰 포함)을 예외 메시지에 넣는 상황을 재현
        server.expect(requestTo("https://api.telegram.org/bot" + token + "/getMe"))
                .andRespond(request -> {
                    throw new java.io.IOException("connect failed: https://api.telegram.org/bot" + token + "/getMe");
                });

        assertThatThrownBy(() -> client.getBotUsername(token))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageStartingWith("유효하지 않은 Bot Token입니다: ")
                .hasMessageContaining("/bot***")
                .hasMessageNotContaining(token);
    }

    @Test
    void getBotUsername_result가_없으면_IllegalArgumentException() {
        server.expect(requestTo("https://api.telegram.org/bottok/getMe"))
                .andRespond(withSuccess("{\"ok\":true}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> client.getBotUsername("tok"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("봇 username을 가져올 수 없습니다");
    }

    @Test
    void escapeHtml_HTML_특수문자만_엔티티로_바꾼다() {
        assertThat(TelegramHttpClient.escapeHtml("502 <html> a&b · 한글")).isEqualTo("502 &lt;html&gt; a&amp;b · 한글");
        assertThat(TelegramHttpClient.escapeHtml(null)).isEmpty();
    }

    @Test
    void 오류_본문은_500자까지_그대로_두고_넘으면_앞부분과_생략_길이만_남긴다() {
        assertThat(TelegramHttpClient.userErrorText("x".repeat(500))).isEqualTo("x".repeat(500));
        assertThat(TelegramHttpClient.userErrorText("x".repeat(501))).isEqualTo("x".repeat(500) + "…(1자 생략)");
        assertThat(TelegramHttpClient.adminErrorText("x".repeat(501)))
                .isEqualTo("<b>⚠️ 관리자 알림</b>\n" + "x".repeat(500) + "…(1자 생략, 전체는 오류 로그)");
    }

    @Test
    void 오류_본문은_자른_뒤_이스케이프해_태그_문자만_있어도_텔레그램_한도_안이다() {
        assertThat(TelegramHttpClient.adminErrorText("&".repeat(10_000))).hasSizeLessThan(4_096).contains("&amp;…(9500자 생략");
    }

    @Test
    void 오류_본문은_이모지_한가운데를_자르지_않는다() {
        assertThat(TelegramHttpClient.userErrorText("x".repeat(499) + "🔴끝")).isEqualTo("x".repeat(499) + "…(3자 생략)");
    }

    @Test
    void 오류_메시지가_없으면_빈_본문이다() {
        assertThat(TelegramHttpClient.userErrorText(null)).isEmpty();
    }
}
