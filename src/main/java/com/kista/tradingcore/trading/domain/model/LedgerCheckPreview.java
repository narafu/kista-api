package com.kista.tradingcore.trading.domain.model;

import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;

import java.math.BigDecimal;

// 미리보기 시 전략 원장(cycle_position.deposit) 대비 BUY 판정 — 배치와 같은 StrategyLedgerBudget 산출. 다음 주문 응답의 ledgerCheck로 그대로 나간다
@Schema(name = "LedgerCheckSummary")
@NullMarked // 패키지에 NullMarked 기본값이 없어 타입에 직접 건다 — @Nullable이 아닌 컴포넌트는 OpenAPI required
public record LedgerCheckPreview(
        @Schema(description = "전략 원장 잔여 (같은 날 저장된 BUY 차감 후, USD)")
        BigDecimal remainingLedger,
        @Schema(description = "오늘 신규 BUY 원본 합계 (USD)")
        BigDecimal requiredBuyUsd,
        @Schema(description = "false면 원장 부족으로 BUY 전체가 거절된다")
        boolean sufficient,
        @Schema(description = "true면 원장에 맞춰 BUY가 축소돼 저장된다")
        boolean trimmed
) {}
