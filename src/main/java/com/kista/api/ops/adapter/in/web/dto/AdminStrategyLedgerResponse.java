package com.kista.api.ops.adapter.in.web.dto;

import com.kista.tradingcore.trading.domain.model.AccountLedger.StrategyLedger;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;

// 관리자 계좌 목록의 전략 1건 최신 원장 — 금액은 계좌 통화
public record AdminStrategyLedgerResponse(
        @Schema(description = "보유 수량 (원장 없음이면 0)")
        BigDecimal holdings,
        @Schema(description = "평단가 (원장 없음·보유 0이면 null)")
        @Nullable BigDecimal avgPrice,
        @Schema(description = "원장 예수금 (원장 없음이면 0)")
        BigDecimal deposit,
        @Schema(description = "평가금 — 보유 × 현재가 (보유 0이면 0, 시세 조회 실패·누락이면 null)")
        @Nullable BigDecimal evaluation
) {
    public static AdminStrategyLedgerResponse from(StrategyLedger ledger) {
        return new AdminStrategyLedgerResponse(ledger.holdings(), ledger.avgPrice(), ledger.deposit(), ledger.evaluation());
    }
}
