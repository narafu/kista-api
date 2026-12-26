package com.kista.shared.platform.telegram;

import io.micrometer.core.instrument.MeterRegistry;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// 텔레그램 Bot API HTTP 전송 공통 유틸 — 발송은 api.notify, 봇 등록 확인(getMe)은 user가 쓰고, 업무 모듈 알림 리스너는 본문 조립(html·escapeHtml)만 쓴다.
// 발송은 best-effort다: 길이 제한·429 재시도·실패 집계를 여기서 맡고, 그래도 실패하면 로그와 카운터만 남기고 삼킨다
@Slf4j
@RequiredArgsConstructor
public class TelegramHttpClient {

    static final String LOCAL_PREFIX = "[LOCAL] "; // local 프로파일 발송 메시지 접두사 — 운영 알림과 구분

    static final int MAX_TEXT_LENGTH = 4_096;              // 텔레그램 sendMessage 본문 한도
    static final String FAILURE_COUNTER = "telegram.send.failures"; // 발송 실패 횟수 — 태그 target(admin·user), reason(http 상태·timeout·io·other)

    // 누구에게 보내는 알림인지 — 실패 지표의 target 태그(소문자)
    public enum Target { ADMIN, USER }

    private static final int OMITTED_NOTE_RESERVE = 32;    // 생략 안내("…(N자 생략)") 자리
    private static final int MAX_RETRY_AFTER_SECONDS = 5;  // 429 대기 상한 — 매매 배치·요청 스레드가 직접 보내므로 더 길면 포기한다
    private static final Pattern RETRY_AFTER_PATTERN = Pattern.compile("\"retry_after\"\\s*:\\s*(\\d{1,9})"); // 429 본문 parameters.retry_after(초)
    private static final int MAX_ERROR_MESSAGE_LENGTH = 500; // 텔레그램 4,096자 한도 안에서 HTML 이스케이프로 늘어나도 넉넉한 길이
    private static final String API_BASE = "https://api.telegram.org";
    private static final Pattern VALID_TOKEN_PATTERN = Pattern.compile("[A-Za-z0-9:_-]+"); // 봇 토큰에 쓰이는 문자 — URL 경로를 바꾸거나 마스킹을 벗어나는 문자를 막는다
    private static final String INVALID_TOKEN_MESSAGE = "유효하지 않은 Bot Token입니다"; // 사용자 응답 detail
    private static final Pattern BOT_TOKEN_PATTERN = Pattern.compile("/bot[^/\\s\"']+"); // URL 경로의 봇 토큰 구간

    private final RestClient telegramRestClient;
    private final String messagePrefix;        // 모든 발송 메시지 앞에 붙는 문구 — 운영은 빈 문자열
    private final MeterRegistry meterRegistry; // 실패 카운터 등록

    // parse_mode=HTML 본문에 넣을 동적 문자열(예외 메시지 등) 이스케이프 — 미이스케이프 '<'·'&'는 텔레그램 400(파싱 실패)으로 알림 유실
    public static String escapeHtml(String text) {
        if (text == null) return "";
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    // HTML 본문 조립 — 문자열 인자는 항상 이스케이프하므로 호출부는 원문을 넘긴다(미리 이스케이프하면 두 번 바뀐다)
    public static String html(String template, Object... args) {
        return template.formatted(Arrays.stream(args).map(arg -> arg instanceof String s ? escapeHtml(s) : arg).toArray());
    }

    // 관리자 오류 알림 본문 — 자른 나머지는 AppErrorRaisedEvent로 app_error_logs에 남으므로 그 위치를 함께 알린다
    public static String adminErrorText(@Nullable String message) {
        return "<b>⚠️ 관리자 알림</b>\n" + escapeHtml(truncate(message));
    }

    // 외부 API 오류는 응답 본문 전체가 예외 메시지에 들어와 수천~만 자가 된다(Spring 7은 본문을 자르지 않는다).
    // 텔레그램 한도(4,096자, 이스케이프 뒤)를 넘으면 발송 자체가 실패해 알림이 사라지므로 앞부분만 보낸다
    private static @Nullable String truncate(@Nullable String message) {
        if (message == null || message.length() <= MAX_ERROR_MESSAGE_LENGTH) return message;
        // 이모지 한가운데(서로게이트 쌍)를 자르면 깨진 문자가 남는다 — 그 글자째 뺀다
        int end = Character.isHighSurrogate(message.charAt(MAX_ERROR_MESSAGE_LENGTH - 1))
                ? MAX_ERROR_MESSAGE_LENGTH - 1 : MAX_ERROR_MESSAGE_LENGTH;
        return message.substring(0, end) + "…(" + (message.length() - end) + "자 생략, 전체는 오류 로그)";
    }

    // HTML 본문을 평문으로 — 태그를 지우고 엔티티를 되돌린다(&amp;는 마지막에 — 이중 해제 방지). HTML을 렌더링하지 않는 FCM도 쓴다
    public static String toPlainText(String html) {
        return html.replaceAll("<[^>]+>", "").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
    }

    // 일반 텍스트 메시지 전송 — 실패해도 예외를 던지지 않는다
    public void sendMessage(Target target, String chatId, String text, String botToken) {
        if (botToken == null || botToken.isBlank()) return;
        Map<String, Object> body = messageBody(chatId, messagePrefix + text);
        try {
            try {
                post(botToken, body);
            } catch (HttpClientErrorException.TooManyRequests e) {
                // 잠깐이면 한 번만 기다렸다 다시 보낸다
                int retryAfter = retryAfterSeconds(e);
                if (retryAfter > MAX_RETRY_AFTER_SECONDS) throw e;
                Thread.sleep(Duration.ofSeconds(retryAfter));
                post(botToken, body);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt(); // 종료 신호를 호출자에게 남긴다
            recordFailure(target, e);
        } catch (Exception e) {
            recordFailure(target, e);
        }
    }

    // 한도를 넘는 본문은 평문으로 앞부분만 보낸다 — HTML을 자르면 태그가 깨져 텔레그램이 400으로 거절한다
    private static Map<String, Object> messageBody(String chatId, String html) {
        if (html.length() <= MAX_TEXT_LENGTH) return Map.of("chat_id", chatId, "text", html, "parse_mode", "HTML");
        String plain = toPlainText(html);
        if (plain.length() <= MAX_TEXT_LENGTH) return Map.of("chat_id", chatId, "text", plain);
        int end = MAX_TEXT_LENGTH - OMITTED_NOTE_RESERVE;
        if (Character.isHighSurrogate(plain.charAt(end - 1))) end--; // 이모지 한가운데(서로게이트 쌍)를 자르지 않는다
        return Map.of("chat_id", chatId, "text", plain.substring(0, end) + "…(" + (plain.length() - end) + "자 생략)");
    }

    // 대기 시간을 알 수 없으면 재시도하지 않도록 최댓값을 돌려준다
    private static int retryAfterSeconds(HttpClientErrorException.TooManyRequests e) {
        Matcher matcher = RETRY_AFTER_PATTERN.matcher(e.getResponseBodyAsString());
        return matcher.find() ? Integer.parseInt(matcher.group(1)) : Integer.MAX_VALUE;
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

    private void post(String botToken, Map<String, Object> body) {
        telegramRestClient.post().uri(API_BASE + "/bot" + botToken + "/sendMessage").body(body).retrieve().body(String.class);
    }

    // 최종 실패만 집계한다(재시도로 성공하면 세지 않음) — 토큰은 로그·태그에 남기지 않는다
    private void recordFailure(Target target, Exception e) {
        log.error("Telegram 메시지 전송 실패: {}", redactToken(e.getMessage()));
        meterRegistry.counter(FAILURE_COUNTER,
                "target", target.name().toLowerCase(Locale.ROOT),
                "reason", failureReason(e)).increment();
    }

    private static String failureReason(Exception e) {
        return switch (e) {
            case RestClientResponseException response -> String.valueOf(response.getStatusCode().value());
            case ResourceAccessException io -> io.getCause() instanceof SocketTimeoutException ? "timeout" : "io";
            default -> "other";
        };
    }

    // 예외 메시지 속 요청 URL의 봇 토큰(/bot<token>)을 마스킹 — null-safe
    private static String redactToken(String message) {
        return message == null ? null : BOT_TOKEN_PATTERN.matcher(message).replaceAll("/bot***");
    }
}
