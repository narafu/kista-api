package com.kista.api.user.domain.auth;

import java.time.Duration;

public final class TokenConstants {
    public static final Duration AT_TTL = Duration.ofHours(1); // 액세스 토큰 수명 — 유출되면 만료까지 주문 권한이라 짧게 둔다
    // 무효화 표시(탈퇴·상태 변경·재사용 탐지) 보관 기간 — AT 수명보다 짧으면 표시가 먼저 사라져 옛 AT가 되살아난다.
    // 배포·롤백 전후로 남아 있는 1일짜리 AT도 덮도록 1일로 둔다
    public static final Duration REVOCATION_TTL = Duration.ofDays(1);
    public static final Duration RT_TTL = Duration.ofDays(5); // 리프레시 토큰 수명 — DB 만료와 쿠키 maxAge가 함께 쓴다
    public static final Duration SESSION_MAX = Duration.ofDays(90); // 로그인 한 번으로 유지되는 최대 기간 — 회전으로 늘어나지 않는다(이미 발급된 AT는 자기 만료까지 유효)

    private TokenConstants() {}
}
