package com.kista.api.ops.adapter.in.telegram;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@Slf4j
@Tag(name = "텔레그램", description = "텔레그램 봇 웹훅 수신 엔드포인트")
@RestController
public class TelegramWebhookController {

    // setWebhook에 넘긴 secret_token을 텔레그램이 매 요청에 싣는 헤더
    static final String SECRET_TOKEN_HEADER = "X-Telegram-Bot-Api-Secret-Token";

    private final TelegramBotService botService;
    private final byte[] webhookSecret;

    // TelegramBotService가 package-private이라 생성자도 package-private
    TelegramWebhookController(TelegramBotService botService,
                              @Value("${telegram.webhook-secret:}") String webhookSecret) {
        this.botService = botService;
        this.webhookSecret = webhookSecret.getBytes(StandardCharsets.UTF_8);
    }

    // 경로는 permitAll(텔레그램은 Bearer를 싣지 못한다)이라 secret_token 헤더가 유일한 인증이다.
    // 설정값이 비었거나 헤더가 없거나 다르면 처리하지 않고 401(fail-closed). 헤더는 텔레그램 전용이라 공개 스펙에서 숨긴다
    @Operation(summary = "텔레그램 웹훅 수신", description = "텔레그램 서버에서 전송하는 Update(버튼 클릭, 메시지 등)를 수신하여 처리.")
    @ApiResponse(responseCode = "200", description = "처리 성공")
    @PostMapping("/telegram/webhook")
    public ResponseEntity<Void> handleWebhook(
            @Parameter(hidden = true) @RequestHeader(value = SECRET_TOKEN_HEADER, required = false) String secretToken,
            @RequestBody TelegramUpdate update) {
        if (!secretMatches(secretToken)) {
            log.warn("텔레그램 웹훅 거부: secret_token 불일치(headerPresent={}, secretConfigured={})",
                    secretToken != null, webhookSecret.length > 0);
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }
        botService.handle(update);
        return ResponseEntity.ok().build();
    }

    // 상수 시간 비교 — 일치한 접두사 길이가 응답 시간으로 새지 않게 한다(InternalTokenAuthFilter와 같은 방식)
    private boolean secretMatches(String secretToken) {
        return webhookSecret.length > 0 && secretToken != null
                && MessageDigest.isEqual(webhookSecret, secretToken.getBytes(StandardCharsets.UTF_8));
    }
}
