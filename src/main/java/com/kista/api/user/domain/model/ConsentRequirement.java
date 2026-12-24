package com.kista.api.user.domain.model;

import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.List;

// 지금 받아야 할 동의
public record ConsentRequirement(
        ConsentKind kind,
        String version,          // 시행 중인 약관 버전
        List<ConsentItem> items, // 이 회원이 동의해야 할 항목
        @Nullable Instant dueAt  // EXISTING의 동의 기한 — SIGNUP은 유예가 없어 null
) {}
