package com.kista.api.user.adapter.in.web.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

// 관리자 알림 종류 on/off 요청 body
public record NotificationTypeEnabledRequest(
        @Schema(description = "해당 종류 수신 여부", example = "true")
        @NotNull(message = "수신 여부는 필수입니다.") Boolean enabled) {}
