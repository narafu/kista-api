package com.kista.api.user.application.event;

import java.util.UUID;

// 토큰 탈취가 의심돼 사용자의 모든 세션을 폐기했다 — 로그아웃·탈퇴에서는 발행하지 않는다
public record UserSessionsRevokedEvent(UUID userId) {}
