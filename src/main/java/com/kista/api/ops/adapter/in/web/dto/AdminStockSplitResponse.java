package com.kista.api.ops.adapter.in.web.dto;

import com.kista.tradingcore.trading.domain.model.StockSplit;
import com.kista.tradingcore.trading.domain.model.StockSplitSource;
import com.kista.tradingcore.trading.domain.model.StockSplitStatus;
import com.kista.tradingcore.trading.domain.model.StockSplitSummary;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

// 관리자 주식분할 응답 DTO
public record AdminStockSplitResponse(
        @Schema(description = "분할 ID")
        UUID id,
        @Schema(description = "종목", example = "TQQQ")
        String ticker,
        @Schema(description = "분할일 (미국 세션일)")
        LocalDate exDate,
        @Schema(description = "분할 전 주식 수 (비율 미정이면 null). 1 → 2가 2:1 분할", example = "1")
        @Nullable BigDecimal fromQuantity,
        @Schema(description = "분할 후 주식 수 (비율 미정이면 null)", example = "2")
        @Nullable BigDecimal toQuantity,
        @Schema(description = "출처 (라벨은 메타 stockSplitSources)")
        StockSplitSource source,
        @Schema(description = "처리 상태 (라벨은 메타 stockSplitStatuses)")
        StockSplitStatus status,
        @Schema(description = "반영할 수 있는 시각 — 분할일 직전 거래 세션의 마감. 그 날짜의 시장 캘린더를 아직 적재하지 않았으면 null")
        @Nullable Instant effectiveAt,
        @Schema(description = "아직 반영하지 않은 대상 전략 수 (발효 전이면 앞으로 반영할 전략 수, 해제한 분할은 0)")
        int pendingCount,
        @Schema(description = "반영한 전략 수. 0보다 크면 확정·해제할 수 없다")
        int appliedCount
) {
    public static AdminStockSplitResponse from(StockSplitSummary summary) {
        StockSplit split = summary.split();
        return new AdminStockSplitResponse(split.id(), split.ticker().name(), split.exDate(),
                split.ratio() == null ? null : split.ratio().from(), split.ratio() == null ? null : split.ratio().to(),
                split.source(), split.status(), summary.effectiveAt(), summary.pendingCount(), summary.appliedCount());
    }
}
