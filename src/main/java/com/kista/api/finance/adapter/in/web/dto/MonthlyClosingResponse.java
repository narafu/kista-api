package com.kista.api.finance.adapter.in.web.dto;

import org.jspecify.annotations.Nullable;
import com.kista.api.finance.domain.model.MonthlyClosing;
import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.util.UUID;

public record MonthlyClosingResponse(
        @Schema(description = "연월", example = "2026-08")
        String month,
        @Schema(description = "완료 여부")
        boolean completed,
        @Schema(description = "완료 전환 시각 (미완료면 null)")
        @Nullable Instant closedAt,
        // 월마다 한 행 — 그룹 소속이면 내 개인 행·그룹 행 중 완료인 행(같으면 그룹 행), 아니면 개인 행. groupId는 그 행의 출처 표시
        @Schema(description = "그룹 마감이면 그룹 ID, 개인 마감이면 null")
        @Nullable UUID groupId
) {
    public static MonthlyClosingResponse from(MonthlyClosing c) {
        return new MonthlyClosingResponse(c.month(), c.completed(), c.closedAt(), c.groupId());
    }
}
