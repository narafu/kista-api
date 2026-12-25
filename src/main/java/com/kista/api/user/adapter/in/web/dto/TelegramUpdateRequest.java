package com.kista.api.user.adapter.in.web.dto;

import jakarta.validation.constraints.Size;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;

// 텔레그램 설정 요청 body
public record TelegramUpdateRequest(
        @Schema(description = "사용자 텔레그램 봇 토큰")
        @NotBlank(message = "텔레그램 봇 토큰은 필수입니다.") String botToken,
        @Schema(description = "텔레그램 채팅 ID")
        @NotBlank(message = "텔레그램 채팅 ID는 필수입니다.")
        @Size(min = 1, max = 50, message = "텔레그램 채팅 ID는 50자 이하여야 합니다.") String chatId) {}
