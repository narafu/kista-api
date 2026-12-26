package com.kista.api.ops.adapter.in.web.dto;

import com.kista.tradingcore.trading.domain.model.AccountLedger.StrategyLedger;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.api.ops.domain.model.StrategyResponse;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

import java.util.UUID;

// 관리자 전략 목록 응답 DTO — 계좌별 전략 드롭다운 및 계좌 목록 내 strategies 배열에 사용
public record AdminStrategyResponse(
        @Schema(description = "전략 고유 ID")
        UUID id,
        @Schema(description = "전략 종류", example = "INFINITE")
        String type,
        @Schema(description = "전략 상태", example = "ACTIVE")
        StrategyStatus status,
        @Schema(description = "거래 종목", example = "SOXL")
        String ticker,
        @Schema(description = "사이클 종료 후 새 사이클 자동 시작 여부", example = "true")
        boolean cycleAutoStart,
        @Schema(description = "새 사이클에 넣는 직전 사이클 수익 비율(%) 0~100", example = "100")
        int cycleReinvestPercent,
        @Schema(description = "최신 원장 (보유·평단가·예수금·평가금) — 계좌 목록 조회에서만 채우고 그 외 응답은 null")
        @Nullable StrategyLedger ledger
) {
    public static AdminStrategyResponse from(StrategyResponse strategy) {
        return from(strategy, null);
    }

    public static AdminStrategyResponse from(StrategyResponse strategy, @Nullable StrategyLedger ledger) {
        return new AdminStrategyResponse(
                strategy.id(),
                strategy.type().name(),
                strategy.status(),
                strategy.ticker().name(),
                strategy.cycleRestart().autoStart(),
                strategy.cycleRestart().reinvestPercent(),
                ledger
        );
    }
}
