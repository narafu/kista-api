package com.kista.api.ops.adapter.in.web.dto;

import org.jspecify.annotations.Nullable;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.Map;

// kista-ui 오류 바운더리(error.tsx/global-error.tsx)가 보고하는 클라이언트 오류 요청 body
public record ClientErrorLogRequest(
        @Schema(description = "오류 유형 (error.name)")
        @NotBlank(message = "오류 유형은 필수입니다.") @Size(max = 255, message = "오류 유형은 255자 이내여야 합니다.") String errorType,
        @Schema(description = "오류 메시지")
        @Size(max = 2000, message = "오류 메시지는 2000자 이내여야 합니다.") @Nullable String message,
        @Schema(description = "스택트레이스")
        @Size(max = 8000, message = "스택트레이스는 8000자 이내여야 합니다.") @Nullable String stackTrace,
        @Schema(description = "발생 위치 메타 (pathname, digest 등)")
        @Size(max = 20, message = "발생 위치 메타는 20개 이내여야 합니다.")
        @Nullable Map<@Size(max = 100, message = "발생 위치 메타의 이름은 100자 이내여야 합니다.") String,
                @Size(max = 500, message = "발생 위치 메타의 값은 500자 이내여야 합니다.") String> context) {}
