package com.kista.shared.platform.telegram;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.Map;
import java.util.regex.Pattern;

// 텔레그램 Bot API HTTP 전송 공통 유틸 — root notify·user(봇 등록 getMe)·trading-core notify가 공용으로 사용
@Slf4j
@RequiredArgsConstructor
public class TelegramHttpClient {

    static final String LOCAL_PREFIX = "[LOCAL] "; // local 프로파일 발송 메시지 접두사 — 운영 알림과 구분

    private static final int MAX_ERROR_MESSAGE_LENGTH = 500; // 텔레그램 4,096자 한도 안에서 HTML 이스케이프로 늘어나도 넉넉한 길이
    private static final String API_BASE = "https://api.telegram.org";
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

    // 관리자 오류 알림 본문 — 자른 나머지는 AppErrorRaisedEvent로 app_error_logs에 남으므로 그 위치를 함께 알린다
    public static String adminErrorText(@Nullable String message) {
        return "<b>⚠️ 관리자 알림</b>\n" + escapeHtml(truncate(message, ", 전체는 오류 로그"));
    }

    // 사용자에게 보내는 오류 본문 — 사용자는 오류 로그를 볼 수 없어 생략 길이만 적는다
    public static String userErrorText(@Nullable String message) {
        return escapeHtml(truncate(message, ""));
    }

    // 외부 API 오류는 응답 본문 전체가 예외 메시지에 들어와 수천~만 자가 된다(Spring 7은 본문을 자르지 않는다).
    // 텔레그램 한도(4,096자, 이스케이프 뒤)를 넘으면 발송 자체가 실패해 알림이 사라지므로 앞부분만 보낸다
    private static @Nullable String truncate(@Nullable String message, String omittedNote) {
        if (message == null || message.length() <= MAX_ERROR_MESSAGE_LENGTH) return message;
        // 이모지 한가운데(서로게이트 쌍)를 자르면 깨진 문자가 남는다 — 그 글자째 뺀다
        int end = Character.isHighSurrogate(message.charAt(MAX_ERROR_MESSAGE_LENGTH - 1))
                ? MAX_ERROR_MESSAGE_LENGTH - 1 : MAX_ERROR_MESSAGE_LENGTH;
        return message.substring(0, end) + "…(" + (message.length() - end) + "자 생략" + omittedNote + ")";
    }

    // 일반 텍스트 메시지 전송
    public void sendMessage(String chatId, String text, String botToken) {
        post(botToken, "sendMessage", Map.of("chat_id", chatId, "text", messagePrefix + text, "parse_mode", "HTML"),
                "Telegram 메시지 전송 실패");
    }

    // getMe로 봇 username 조회 — 위 발송 메서드와 달리 오류를 삼키지 않고 IllegalArgumentException으로 전파(토큰 검증 용도)
    public String getBotUsername(String botToken) {
        try {
            String url = API_BASE + "/bot" + botToken + "/getMe";
            Map<String, Object> response = telegramRestClient.get().uri(url).retrieve().body(Map.class);
            if (response == null || !Boolean.TRUE.equals(response.get("ok"))) {
                throw new IllegalArgumentException("유효하지 않은 Bot Token입니다");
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
            // 예외 메시지에 요청 URL(/bot<token>/...)이 포함되므로 토큰을 마스킹한 뒤 로그·응답에 사용
            log.warn("Telegram getMe 실패: {}", redactToken(e.getMessage()));
            throw new IllegalArgumentException("유효하지 않은 Bot Token입니다: " + redactToken(e.getMessage()), e);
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
