package com.kista.shared.platform.telegram;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.Map;
import java.util.regex.Pattern;

// 텔레그램 Bot API HTTP 전송 공통 유틸 — root notify·user(봇 등록 getMe)·trading-core notify가 공용으로 사용
@Slf4j
@RequiredArgsConstructor
public class TelegramHttpClient {

    static final String LOCAL_PREFIX = "[LOCAL] "; // local 프로파일 발송 메시지 접두사 — 운영 알림과 구분

    private static final String API_BASE = "https://api.telegram.org";
    private static final Pattern VALID_TOKEN_PATTERN = Pattern.compile("[A-Za-z0-9:_-]+"); // 봇 토큰에 쓰이는 문자 — URL 경로를 바꾸거나 마스킹을 벗어나는 문자를 막는다
    private static final String INVALID_TOKEN_MESSAGE = "유효하지 않은 Bot Token입니다"; // 사용자 응답 detail
    private static final Pattern BOT_TOKEN_PATTERN = Pattern.compile("/bot[^/\\s\"']+"); // URL 경로의 봇 토큰 구간

    private final RestClient telegramRestClient;
    private final String messagePrefix; // 모든 발송 메시지 앞에 붙는 문구 — 운영은 빈 문자열

    // 접두사 없는 클라이언트 (운영·테스트)
    public TelegramHttpClient(RestClient telegramRestClient) {
        this(telegramRestClient, "");
    }

    // parse_mode=HTML 본문에 넣을 동적 문자열(예외 메시지 등) 이스케이프 — 미이스케이프 '<'·'&'는 텔레그램 400(파싱 실패)으로 알림 유실
    public static String escapeHtml(String text) {
        if (text == null) return "";
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    // 일반 텍스트 메시지 전송
    public void sendMessage(String chatId, String text, String botToken) {
        post(botToken, "sendMessage", Map.of("chat_id", chatId, "text", messagePrefix + text, "parse_mode", "HTML"),
                "Telegram 메시지 전송 실패");
    }

    // getMe로 봇 username 조회 — 위 발송 메서드와 달리 오류를 삼키지 않고 IllegalArgumentException으로 전파(토큰 검증 용도)
    public String getBotUsername(String botToken) {
        if (!VALID_TOKEN_PATTERN.matcher(botToken).matches()) {
            throw new IllegalArgumentException(INVALID_TOKEN_MESSAGE);
        }
        try {
            String url = API_BASE + "/bot" + botToken + "/getMe";
            Map<String, Object> response = telegramRestClient.get().uri(url).retrieve().body(Map.class);
            if (response == null || !Boolean.TRUE.equals(response.get("ok"))) {
                throw new IllegalArgumentException(INVALID_TOKEN_MESSAGE);
            }
            // 응답 구조: { ok: true, result: { username: "narafu_kista_bot", ... } }
            // result가 없거나 Map이 아니거나 username이 String이 아니면 NPE/ClassCastException 대신 IAE로 통일
            if (!(response.get("result") instanceof Map<?, ?> result)
                    || !(result.get("username") instanceof String username)
                    || username.isBlank()) {
                throw new IllegalArgumentException("봇 username을 가져올 수 없습니다");
            }
            return username;
        } catch (RestClientException e) {
            // 예외 메시지에 요청 URL(/bot<token>/...)이 포함되므로 로그는 마스킹하고, 던지는 예외에는 메시지도 cause도 싣지 않는다
            log.warn("Telegram getMe 실패: {}", redactToken(e.getMessage()));
            // 텔레그램이 토큰을 거절한 응답(401 무효, 404 형식 오류)만 토큰 오류다 — 나머지는 장애·한도·통신 오류
            boolean tokenRejected = e instanceof HttpClientErrorException.Unauthorized || e instanceof HttpClientErrorException.NotFound;
            throw new IllegalArgumentException(tokenRejected ? INVALID_TOKEN_MESSAGE
                    : "텔레그램에 연결하지 못했습니다. 잠시 후 다시 시도할 수 있습니다.");
        }
    }

    // sendMessage 전송 로직 — 빈 토큰 가드 + POST + 오류 로깅
    private void post(String botToken, String endpoint, Object body, String errorMessage) {
        if (botToken == null || botToken.isBlank()) return;
        try {
            String url = API_BASE + "/bot" + botToken + "/" + endpoint;
            telegramRestClient.post().uri(url).body(body).retrieve().body(String.class);
        } catch (Exception e) {
            log.error("{}: {}", errorMessage, redactToken(e.getMessage()));
        }
    }

    // 예외 메시지 속 요청 URL의 봇 토큰(/bot<token>)을 마스킹 — null-safe
    private static String redactToken(String message) {
        return message == null ? null : BOT_TOKEN_PATTERN.matcher(message).replaceAll("/bot***");
    }
}
