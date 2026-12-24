package com.kista.api.ops.adapter.in.web.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import com.kista.api.user.domain.model.UserRole;
import jakarta.validation.constraints.NotNull;

// 관리자 역할 변경 요청 body
public record AdminRoleRequest(
        @Schema(description = "부여할 역할")
        @NotNull(message = "부여할 역할은 필수입니다.") UserRole role) {}
