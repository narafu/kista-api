package com.kista.api.user.domain.auth;

import java.time.Instant;
import java.util.UUID;

public record RefreshToken(
        UUID id,           // 생성 시 null (@UuidGenerator)
        UUID userId,
        String tokenHash,  // SHA-256 hex(rawToken) — 64자
        String userAgent,  // nullable, 진단용 기록(기기 구분에 쓰지 않는다)
        Instant expiresAt,
        Instant rotatedAt, // 회전 시각 — null이면 미회전, 회전 행은 만료까지 보존(재시도·재사용 탐지용)
        Instant createdAt, // 생성 시 null (DB DEFAULT now())
        Instant sessionStartedAt // 로그인 시각 — 회전해도 이어받는다
) {

    // 로그인 — 새 세션을 연다. id·rotatedAt·createdAt은 DB가 채움
    public static RefreshToken startSession(UUID userId, String tokenHash, String userAgent, Instant now) {
        return issue(userId, tokenHash, userAgent, now, now);
    }

    // 회전 — 세션 시작 시각을 이어받은 후계
    public RefreshToken successor(String successorHash, String userAgent, Instant now) {
        return issue(userId, successorHash, userAgent, now, sessionStartedAt);
    }

    // 만료는 세션 최대 기간을 넘지 않는다 — 그래서 만료 검사 하나로 두 한도를 모두 막는다
    private static RefreshToken issue(UUID userId, String tokenHash, String userAgent, Instant now, Instant sessionStartedAt) {
        Instant sliding = now.plus(TokenConstants.RT_TTL);
        Instant sessionEnd = sessionStartedAt.plus(TokenConstants.SESSION_MAX);
        return new RefreshToken(null, userId, tokenHash, userAgent,
                sliding.isBefore(sessionEnd) ? sliding : sessionEnd, null, null, sessionStartedAt);
    }
}
