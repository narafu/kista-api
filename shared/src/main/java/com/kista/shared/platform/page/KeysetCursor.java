package com.kista.shared.platform.page;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;
import java.util.function.Function;

// keyset 커서 코덱 — 정렬값들과 id를 '|'로 이어 Base64url(패딩 없음)로 감싼 불투명 문자열
public final class KeysetCursor {

    private static final String SEPARATOR = "|"; // part 구분자
    private static final String INVALID = "커서가 올바르지 않습니다."; // 디코딩 실패 공통 메시지

    private KeysetCursor() {
    }

    // 마지막 part만 '|'를 포함해도 된다(decode가 parts 개수로 분할하므로)
    public static String encode(String... parts) {
        String body = String.join(SEPARATOR, parts);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(body.getBytes(StandardCharsets.UTF_8));
    }

    // 디코딩 실패·part 개수 불일치·parser 예외는 모두 같은 IAE
    public static <T> T decode(String raw, int parts, Function<List<String>, T> parser) {
        try {
            String body = new String(Base64.getUrlDecoder().decode(raw), StandardCharsets.UTF_8);
            // 마지막 part에 '|'가 있어도 되도록 parts개로만 분할
            String[] split = body.split("\\|", parts);
            if (split.length != parts) {
                throw new IllegalArgumentException(INVALID);
            }
            return parser.apply(List.of(split));
        } catch (RuntimeException e) {
            throw new IllegalArgumentException(INVALID);
        }
    }
}
