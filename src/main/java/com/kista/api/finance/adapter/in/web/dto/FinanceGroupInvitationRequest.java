package com.kista.api.finance.adapter.in.web.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Positive;

public record FinanceGroupInvitationRequest(
        @Schema(description = "초대 유효 시간 (시간 단위, 1~720)", example = "72")
        @Positive(message = "초대 유효 시간은 0보다 커야 합니다.")
        @Max(value = 720, message = "초대 유효 시간은 720시간(30일) 이하여야 합니다.") long expiresInHours
) {}
