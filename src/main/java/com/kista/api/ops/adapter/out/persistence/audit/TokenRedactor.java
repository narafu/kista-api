package com.kista.api.ops.adapter.out.persistence.audit;

import org.jspecify.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

// 오류 로그 저장 전 토큰 가리기 — 관리자 화면에 그대로 보이므로 로그인 토큰·봇 토큰이 DB에 남지 않게 한다
final class TokenRedactor {

    private static final String MASK = "***"; // 가린 자리 표시
    // Authorization 헤더 값 — 16자 미만은 "Bearer token expired" 같은 설명 문장이라 두고, 뒤에 이어지는 낱말도 삼키지 않는다
    private static final Pattern BEARER = Pattern.compile("(?i)(\\bBearer\\s+)[\\w.~+/=-]{16,}");
    // JWT — 헤더가 {"로 시작해 base64url이 항상 eyJ다. 뒤가 잘린 것도 가린다
    private static final Pattern JWT = Pattern.compile("\\beyJ[\\w-]{10,}(?:\\.[\\w-]*){0,2}");
    // 텔레그램 봇 API URL의 토큰 — 통신 오류 메시지에 URL이 그대로 실린다
    private static final Pattern TELEGRAM_BOT = Pattern.compile("(/bot)\\d+:[\\w-]+");

    private TokenRedactor() {}

    static @Nullable String redact(@Nullable String text) {
        if (text == null) return null;
        String redacted = BEARER.matcher(text).replaceAll("$1" + MASK);
        redacted = JWT.matcher(redacted).replaceAll(MASK);
        return TELEGRAM_BOT.matcher(redacted).replaceAll("$1" + MASK);
    }

    static @Nullable Map<String, String> redact(@Nullable Map<String, String> context) {
        if (context == null) return null;
        Map<String, String> redacted = new LinkedHashMap<>();
        context.forEach((key, value) -> redacted.put(key, redact(value)));
        return redacted;
    }
}
