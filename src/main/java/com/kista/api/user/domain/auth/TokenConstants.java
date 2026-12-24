package com.kista.api.user.domain.auth;

import java.time.Duration;

public final class TokenConstants {
    public static final Duration AT_TTL = Duration.ofDays(1);
    public static final Duration RT_TTL = Duration.ofDays(5); // 리프레시 토큰 수명 — DB 만료와 쿠키 maxAge가 함께 쓴다
    public static final Duration SESSION_MAX = Duration.ofDays(90); // 로그인 한 번으로 유지되는 최대 기간 — 회전으로 늘어나지 않는다(이미 발급된 AT는 자기 만료까지 유효)

    private TokenConstants() {}
}
