package com.kista.api.ops.adapter.in.web.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import com.kista.api.user.domain.model.UserStatus;
import jakarta.validation.constraints.NotNull;

// 관리자 사용자 상태 변경 요청 body — ACTIVE(승인) / REJECTED(거절)
public record AdminStatusRequest(
        @Schema(description = "변경할 계정 상태", example = "ACTIVE")
        @NotNull(message = "변경할 상태는 필수입니다.") UserStatus status) {}
