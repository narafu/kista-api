package com.kista.api.ops.domain.model;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;

// 관리자 대시보드 통계 — 이 record가 그대로 응답이라 필드를 바꾸면 API가 바뀐다
@Schema(name = "AdminDashboardResponse")
@NullMarked // 패키지에 NullMarked 기본값이 없어 타입에 직접 건다 — 빠지면 OpenAPI required가 사라진다
public record AdminStats(
        @Schema(description = "전체 사용자 수") long totalUsers,
        @Schema(description = "승인 대기 수") long pendingCount,
        @Schema(description = "승인된 수") long activeCount,
        @Schema(description = "거절된 수") long rejectedCount,
        @Schema(description = "전체 계좌 수") long totalAccounts
) {}
