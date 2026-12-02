package com.kista.shared.platform.internalapi;

import jakarta.validation.constraints.NotBlank;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

@Validated
@ConfigurationProperties(prefix = "internal.api")
public record InternalApiProperties(
        @NotBlank String token // X-Internal-Token 값 — INTERNAL_API_TOKEN과 동일 소스. 빈값이면 /api/internal/**이 항상 401이라 기동 실패시킨다
) {
    public static final String TOKEN_HEADER = "X-Internal-Token"; // InternalTokenAuthFilter(수신) 헤더명
}
