package com.kista.api.admin.adapter.in.web.dto;

import org.jspecify.annotations.Nullable;
import io.swagger.v3.oas.annotations.media.Schema;
import com.kista.api.user.domain.model.UserRole;

// 관리자 역할 변경 요청 body
public record AdminRoleRequest(
        @Schema(description = "부여할 역할")
        @Nullable UserRole role) {}
