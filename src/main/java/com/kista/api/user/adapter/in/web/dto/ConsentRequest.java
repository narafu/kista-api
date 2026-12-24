package com.kista.api.user.adapter.in.web.dto;

import com.kista.api.user.domain.model.ConsentItem;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;

import java.util.List;

public record ConsentRequest(
        @Schema(description = "동의한 항목 — GET /api/auth/me의 consent.items를 모두 담는다")
        @NotNull(message = "동의 항목은 필수입니다.") List<@NotNull(message = "동의 항목은 비울 수 없습니다.") ConsentItem> items
) {}
