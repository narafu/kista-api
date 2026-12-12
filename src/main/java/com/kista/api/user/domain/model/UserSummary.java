package com.kista.api.user.domain.model;

import java.time.Instant;
import java.util.UUID;
import org.springframework.modulith.NamedInterface;

// 사용자 요약 read-model(관리자 화면이 소비) — User record와 분리하여 가입 일시를 안전하게 노출
@NamedInterface("api")
public record UserSummary(
        UUID id,
        String nickname,
        UserStatus status,
        UserRole role,
        Instant createdAt     // 가입 일시 (BaseAuditEntity에서 직접 읽어옴)
) {}
