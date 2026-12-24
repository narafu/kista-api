package com.kista.api.user.domain.model;

import java.time.Instant;
import java.util.UUID;

// 동의 기록 한 건 — 회원·버전·항목마다 하나
public record UserConsent(UUID userId, String termsVersion, ConsentItem item, Instant agreedAt) {}
