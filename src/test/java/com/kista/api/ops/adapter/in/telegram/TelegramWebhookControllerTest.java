package com.kista.api.ops.adapter.in.telegram;

import com.kista.shared.platform.security.InternalTokenAuthFilter;
import com.kista.shared.platform.security.JwtAuthFilter;
import com.kista.shared.platform.security.SecurityConfig;
import com.kista.shared.platform.security.TokenBlacklistPort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.kista.api.ops.application.port.output.AppErrorLogPort;
import com.kista.api.app.RootSecurityPolicy;

@WebMvcTest(TelegramWebhookController.class)
@Execution(ExecutionMode.SAME_THREAD)
@Import({SecurityConfig.class, RootSecurityPolicy.class, JwtAuthFilter.class, InternalTokenAuthFilter.class})
@TestPropertySource(properties = "telegram.webhook-secret=" + TelegramWebhookControllerTest.SECRET)
class TelegramWebhookControllerTest {

    static final String SECRET = "webhook-secret-for-test";
    private static final String HELP_UPDATE = "{\"update_id\":1,\"message\":{\"message_id\":1,\"chat\":{\"id\":12345},\"text\":\"/help\"}}";

    @Autowired MockMvc mockMvc;
    @MockitoBean AppErrorLogPort appErrorLogPort;
    @MockitoBean JwtDecoder jwtDecoder; // JwtAuthFilter 의존성 — JwtDecoderConfig bean 실제 파싱 방지
    @MockitoBean TokenBlacklistPort tokenBlacklistPort; // JwtAuthFilter 블랙리스트 체크 의존성
    @MockitoBean TelegramBotService botService;

    private static MockHttpServletRequestBuilder webhook(String body) {
        return post("/telegram/webhook").contentType(MediaType.APPLICATION_JSON).content(body);
    }

    @Test
    void webhook_accepts_valid_payload_and_returns_200() throws Exception {
        // /telegram/webhook은 RootSecurityPolicy에서 permitAll — Bearer 없이 secret_token 헤더로만 인증한다
        mockMvc.perform(webhook(HELP_UPDATE).header(TelegramWebhookController.SECRET_TOKEN_HEADER, SECRET))
                .andExpect(status().isOk());
        verify(botService).handle(any());
    }

    @Test
    void webhook_with_no_message_field_returns_200() throws Exception {
        mockMvc.perform(webhook("{\"update_id\":2}").header(TelegramWebhookController.SECRET_TOKEN_HEADER, SECRET))
                .andExpect(status().isOk());
    }

    @Test
    void webhook_without_secret_header_is_rejected() throws Exception {
        mockMvc.perform(webhook(HELP_UPDATE)).andExpect(status().isUnauthorized());
        verify(botService, never()).handle(any());
    }

    @Test
    void webhook_with_wrong_secret_is_rejected() throws Exception {
        // 길이가 같거나 접두사만 맞는 값도 거부한다
        for (String wrong : new String[]{"webhook-secret-for-tesX", "webhook-secret", SECRET + "x", ""}) {
            mockMvc.perform(webhook(HELP_UPDATE).header(TelegramWebhookController.SECRET_TOKEN_HEADER, wrong))
                    .andExpect(status().isUnauthorized());
        }
        verify(botService, never()).handle(any());
    }

    @Test
    void webhook_rejects_everything_when_secret_is_not_configured() {
        // TELEGRAM_WEBHOOK_SECRET 누락(빈값)이면 빈 헤더·임의 헤더 모두 거부 — 설정 누락이 공개 웹훅으로 이어지지 않는다
        TelegramWebhookController unconfigured = new TelegramWebhookController(botService, "");
        TelegramUpdate update = new TelegramUpdate(3L, null, null);
        for (String header : new String[]{null, "", "anything"}) {
            assertThat(unconfigured.handleWebhook(header, update).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        }
        verify(botService, never()).handle(any());
    }
}
