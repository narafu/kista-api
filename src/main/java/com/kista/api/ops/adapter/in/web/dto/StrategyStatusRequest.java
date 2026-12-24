package com.kista.api.ops.adapter.in.web.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import jakarta.validation.constraints.NotNull;

// 관리자 전략 상태 변경 요청 DTO — ACTIVE(재개) / PAUSED(일시중지)
public record StrategyStatusRequest(
        @Schema(description = "변경할 전략 상태 — ACTIVE(재개) / PAUSED(일시중지)", example = "PAUSED")
        @NotNull(message = "변경할 상태는 필수입니다.") StrategyStatus status) {}
