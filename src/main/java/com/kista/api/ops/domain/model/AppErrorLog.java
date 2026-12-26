package com.kista.api.ops.domain.model;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

// 서버 오류 로그 1건 — 이 record가 그대로 응답이라 필드를 바꾸면 API가 바뀐다
@Schema(name = "ErrorLogResponse")
@NullMarked // 패키지에 NullMarked 기본값이 없어 타입에 직접 건다 — @Nullable이 아닌 컴포넌트는 OpenAPI required
public record AppErrorLog(
        @Schema(description = "오류 로그 고유 ID")
        UUID id,
        @Schema(description = "예외 클래스 단순명")
        String errorType,
        @Schema(description = "예외 메시지")
        @Nullable String message,
        @Schema(description = "전체 스택트레이스")
        @Nullable String stackTrace,
        @Schema(description = "발생 위치 메타데이터")
        @Nullable Map<String, String> context,
        @Schema(description = "기록 일시")
        Instant createdAt
) {}
