package com.kista.shared.platform.telegram;

import java.time.LocalDate;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.response.DefaultResponseCreator;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.concurrent.atomic.AtomicReference;

import static com.kista.shared.platform.telegram.TelegramHttpClient.Target.ADMIN;
import static com.kista.shared.platform.telegram.TelegramHttpClient.Target.USER;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withRawStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class TelegramHttpClientTest {

    MockRestServiceServer server;
    TelegramHttpClient client;

    final SimpleMeterRegistry meters = new SimpleMeterRegistry();

    private TelegramHttpClient client(RestClient.Builder builder, String prefix) {
        return new TelegramHttpClient(builder.build(), prefix, meters);
    }

    private double failures(String target, String reason) {
        return meters.counter(TelegramHttpClient.FAILURE_COUNTER, "target", target, "reason", reason).count();
    }

    // 발송 본문을 잡아 둔다
    private AtomicReference<JsonNode> captureBody() {
        AtomicReference<JsonNode> body = new AtomicReference<>();
        server.expect(requestTo("https://api.telegram.org/bottok/sendMessage")).andRespond(request -> {
            body.set(new ObjectMapper().readTree(((MockClientHttpRequest) request).getBodyAsString()));
            return withSuccess("{}", MediaType.APPLICATION_JSON).createResponse(request);
        });
        return body;
    }

    private static DefaultResponseCreator tooManyRequests(int retryAfter) {
        return withStatus(HttpStatus.TOO_MANY_REQUESTS).contentType(MediaType.APPLICATION_JSON)
                .body("{\"ok\":false,\"error_code\":429,\"parameters\":{\"retry_after\":" + retryAfter + "}}");
    }

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        client = client(builder, "");
    }

    @Test
    void sendMessage_텔레그램_sendMessage_엔드포인트로_전송한다() {
        server.expect(requestTo("https://api.telegram.org/bottok/sendMessage"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"chat_id\":\"c1\"")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"text\":\"hi\"")))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        client.sendMessage(USER, "c1", "hi", "tok");

        server.verify();
    }

    @Test
    void 접두사가_있으면_sendMessage_본문_앞에_붙인다() {
        RestClient.Builder builder = RestClient.builder();
        server = MockRestServiceServer.bindTo(builder).build();
        TelegramHttpClient local = client(builder, TelegramHttpClient.LOCAL_PREFIX);
        server.expect(requestTo("https://api.telegram.org/bottok/sendMessage"))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("\"text\":\"[LOCAL] hi\"")))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        local.sendMessage(USER, "c1", "hi", "tok");

        server.verify();
    }

    @Test
    void sendMessage_빈_토큰이면_호출하지_않는다() {
        client.sendMessage(USER, "c1", "hi", " ");

        server.verify(); // 기대 요청 0건 — 호출이 있었다면 실패
    }

    @Test
    void 전송_실패는_예외를_삼킨다() {
        server.expect(requestTo("https://api.telegram.org/bottok/sendMessage")).andRespond(withServerError());

        client.sendMessage(USER, "c1", "hi", "tok"); // 예외 전파 없음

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

    @ParameterizedTest
    @ValueSource(ints = {401, 404})
    void getBotUsername_텔레그램이_토큰을_거절하면_고정_문구로_알린다(int status) {
        server.expect(requestTo("https://api.telegram.org/bottok/getMe"))
                .andRespond(withRawStatus(status).contentType(MediaType.APPLICATION_JSON).body("{\"ok\":false,\"description\":\"Unauthorized\"}"));

        assertThatThrownBy(() -> client.getBotUsername("tok"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("유효하지 않은 Bot Token입니다")
                .hasNoCause();
    }

    @Test
    void getBotUsername_텔레그램_장애는_토큰_오류로_말하지_않는다() {
        server.expect(requestTo("https://api.telegram.org/bottok/getMe")).andRespond(withServerError());

        assertThatThrownBy(() -> client.getBotUsername("tok"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("텔레그램에 연결하지 못했습니다. 잠시 후 다시 시도할 수 있습니다.")
                .hasNoCause();
    }

    @Test
    void getBotUsername_통신_오류_예외에_토큰이_남지_않는다() {
        String token = "123456:SECRET-token";
        // 전송 계층 I/O 오류 — Spring이 요청 URL(토큰 포함)을 예외 메시지에 넣으므로 cause로도 남기지 않는다
        server.expect(requestTo("https://api.telegram.org/bot" + token + "/getMe"))
                .andRespond(request -> {
                    throw new java.io.IOException("connect failed: https://api.telegram.org/bot" + token + "/getMe");
                });

        assertThatThrownBy(() -> client.getBotUsername(token))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("텔레그램에 연결하지 못했습니다. 잠시 후 다시 시도할 수 있습니다.")
                .hasNoCause();
    }

    @ParameterizedTest
    @ValueSource(strings = {"123:AB/SECRET", "123:{SECRET}", "123:AB SECRET", "123:AB?x"})
    void getBotUsername_토큰에_쓰지_않는_문자가_있으면_호출하지_않는다(String token) {
        assertThatThrownBy(() -> client.getBotUsername(token))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("유효하지 않은 Bot Token입니다");

        server.verify(); // 기대 요청 0건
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
    void html은_문자열_인자만_한_번_이스케이프하고_틀의_태그는_남긴다() {
        assertThat(TelegramHttpClient.html("<b>%s</b> %d건 %s", "a<b>&amp;", 3, LocalDate.of(2026, 12, 24)))
                .isEqualTo("<b>a&lt;b&gt;&amp;amp;</b> 3건 2026-12-24");
    }

    @Test
    void 오류_본문은_500자까지_그대로_두고_넘으면_앞부분과_생략_길이만_남긴다() {
        assertThat(TelegramHttpClient.adminErrorText("x".repeat(500))).isEqualTo("<b>⚠️ 관리자 알림</b>\n" + "x".repeat(500));
        assertThat(TelegramHttpClient.adminErrorText("x".repeat(501)))
                .isEqualTo("<b>⚠️ 관리자 알림</b>\n" + "x".repeat(500) + "…(1자 생략, 전체는 오류 로그)");
    }

    @Test
    void 오류_본문은_자른_뒤_이스케이프해_태그_문자만_있어도_텔레그램_한도_안이다() {
        assertThat(TelegramHttpClient.adminErrorText("&".repeat(10_000))).hasSizeLessThan(4_096).contains("&amp;…(9500자 생략");
    }

    @Test
    void 오류_본문은_이모지_한가운데를_자르지_않는다() {
        assertThat(TelegramHttpClient.adminErrorText("x".repeat(499) + "🔴끝")).endsWith("x".repeat(499) + "…(3자 생략, 전체는 오류 로그)");
    }

    @Test
    void 오류_메시지가_없으면_빈_본문이다() {
        assertThat(TelegramHttpClient.adminErrorText(null)).isEqualTo("<b>⚠️ 관리자 알림</b>\n");
    }

    @Test
    void 실패_지표의_target은_호출자가_정하고_이유별로_집계한다() {
        server.expect(requestTo("https://api.telegram.org/bottok/sendMessage")).andRespond(withServerError());
        server.expect(requestTo("https://api.telegram.org/botadmin/sendMessage"))
                .andRespond(request -> { throw new java.net.SocketTimeoutException("Read timed out"); });

        client.sendMessage(USER, "c1", "hi", "tok");
        client.sendMessage(ADMIN, "c1", "hi", "admin");

        assertThat(failures("user", "500")).isEqualTo(1);
        assertThat(failures("admin", "timeout")).isEqualTo(1);
    }

    @Test
    void 짧은_429는_한_번_기다렸다_다시_보내고_실패로_세지_않는다() {
        server.expect(requestTo("https://api.telegram.org/bottok/sendMessage")).andRespond(tooManyRequests(0));
        server.expect(requestTo("https://api.telegram.org/bottok/sendMessage")).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        client.sendMessage(USER, "c1", "hi", "tok");

        server.verify();
        assertThat(failures("user", "429")).isZero();
    }

    @Test
    void 재시도도_429면_포기하고_한_번만_집계한다() {
        server.expect(ExpectedCount.twice(), requestTo("https://api.telegram.org/bottok/sendMessage")).andRespond(tooManyRequests(0));

        client.sendMessage(USER, "c1", "hi", "tok");

        server.verify();
        assertThat(failures("user", "429")).isEqualTo(1);
    }

    @Test
    void 오래_기다려야_하는_429는_재시도하지_않는다() {
        server.expect(ExpectedCount.once(), requestTo("https://api.telegram.org/bottok/sendMessage")).andRespond(tooManyRequests(6));

        client.sendMessage(USER, "c1", "hi", "tok");

        server.verify();
        assertThat(failures("user", "429")).isEqualTo(1);
    }

    @Test
    void 한도_안의_본문은_HTML_그대로_보낸다() {
        AtomicReference<JsonNode> body = captureBody();

        client.sendMessage(USER, "c1", "a".repeat(4_096), "tok");

        assertThat(body.get().get("text").asString()).hasSize(4_096);
        assertThat(body.get().get("parse_mode").asString()).isEqualTo("HTML");
    }

    @Test
    void 한도를_넘으면_태그와_엔티티를_푼_평문_앞부분과_생략_길이를_보낸다() {
        AtomicReference<JsonNode> body = captureBody();

        client.sendMessage(USER, "c1", "<b>제목</b>&lt;" + "a".repeat(5_000), "tok");

        String text = body.get().get("text").asString();
        assertThat(text).startsWith("제목<a").endsWith("…(939자 생략)").hasSizeLessThanOrEqualTo(4_096);
        assertThat(body.get().has("parse_mode")).isFalse();
    }

    @Test
    void 태그를_지워_한도_안이면_생략_없이_평문으로_보낸다() {
        AtomicReference<JsonNode> body = captureBody();

        client.sendMessage(USER, "c1", "<b>" + "a".repeat(4_093) + "</b>", "tok");

        assertThat(body.get().get("text").asString()).isEqualTo("a".repeat(4_093));
        assertThat(body.get().has("parse_mode")).isFalse();
    }

    @Test
    void 이모지_한가운데를_자르지_않는다() {
        AtomicReference<JsonNode> body = captureBody();

        client.sendMessage(USER, "c1", "a" + "😀".repeat(3_000), "tok");

        String kept = body.get().get("text").asString().split("…")[0];
        assertThat(Character.isLowSurrogate(kept.charAt(kept.length() - 1))).isTrue();
    }
}
