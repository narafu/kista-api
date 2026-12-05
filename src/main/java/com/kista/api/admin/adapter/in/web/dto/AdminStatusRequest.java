package com.kista.api.admin.adapter.in.web.dto;

import org.jspecify.annotations.Nullable;
import io.swagger.v3.oas.annotations.media.Schema;
import com.kista.api.user.domain.model.UserStatus;

// 관리자 사용자 상태 변경 요청 body — ACTIVE(승인) / REJECTED(거절)
public record AdminStatusRequest(
        @Schema(description = "변경할 계정 상태", example = "ACTIVE")
        @Nullable UserStatus status) {}
