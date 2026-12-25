package com.kista.api.ops.domain.model;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

// 관리자 액션 감사 기록 1건 — 이 record가 그대로 응답이라 필드를 바꾸면 API가 바뀐다
@Schema(name = "AuditLogResponse")
@NullMarked // 패키지에 NullMarked 기본값이 없어 타입에 직접 건다 — @Nullable이 아닌 컴포넌트는 OpenAPI required
public record AuditLog(
        @Schema(description = "감사 로그 고유 ID")
        UUID id,
        @Schema(description = "액션을 수행한 관리자 사용자 ID")
        @Nullable UUID adminId,
        @Schema(description = "액션 유형", example = "RUNTIME_SETTINGS_UPDATE")
        String action,
        @Schema(description = "액션 대상 리소스 종류")
        @Nullable String targetType,
        @Schema(description = "액션 대상 리소스 ID")
        @Nullable UUID targetId,
        @Schema(description = "액션 상세 데이터")
        @Nullable Map<String, Object> payload,
        @Schema(description = "기록 일시")
        Instant createdAt
) {}
