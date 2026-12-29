package com.kista.api.user.domain.model;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;
import org.springframework.modulith.NamedInterface;

import java.time.Instant;
import java.util.UUID;

// 사용자 요약 read-model — User record와 분리하여 가입 일시를 안전하게 노출. 관리자 사용자 목록의 응답이기도 해 필드를 바꾸면 API가 바뀐다
@Schema(name = "AdminUserResponse")
@NamedInterface("api")
@NullMarked // 패키지에 NullMarked 기본값이 없어 타입에 직접 건다 — @Nullable이 아닌 컴포넌트는 OpenAPI required
public record UserSummary(
        @Schema(description = "사용자 고유 ID") UUID id,
        @Schema(description = "닉네임") @Nullable String nickname,
        @Schema(description = "계정 상태") UserStatus status,
        @Schema(description = "역할") UserRole role,
        @Schema(description = "가입 일시") Instant createdAt, // BaseAuditEntity에서 직접 읽어옴
        @Schema(description = "마지막 접속 일시(로그인·토큰 갱신 성공 시점). 기록이 없으면 null") @Nullable Instant lastAccessedAt
) {}
