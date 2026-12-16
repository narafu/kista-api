package com.kista.api.ops.adapter.in.web.dto;

import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.trading.domain.model.AccountLedger;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;

// 관리자 계좌 목록의 계좌 원장 합계 — 금액은 모두 계좌 통화, 종료(ARCHIVED) 전략 제외
public record AdminAccountLedgerResponse(
        @Schema(description = "계좌 통화", example = "USD")
        Currency currency,
        @Schema(description = "예수금 합 — 종료 제외 전략들의 최신 원장 예수금 합")
        BigDecimal deposit,
        @Schema(description = "평가금 합 — 원장 보유 × 현재가 합 (시세 조회 실패·누락이면 null)")
        @Nullable BigDecimal evaluation
) {
    public static AdminAccountLedgerResponse from(AccountLedger ledger) {
        return new AdminAccountLedgerResponse(ledger.currency(), ledger.deposit(), ledger.evaluation());
    }
}
