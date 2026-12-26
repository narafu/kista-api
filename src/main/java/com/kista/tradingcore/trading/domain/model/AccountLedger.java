package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.kernel.Currency;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.util.Map;
import java.util.UUID;

// 관리자 계좌 목록용 계좌 원장 — 합계는 ARCHIVED 제외 전략, 전략별 원장은 보관 전략까지 담는다 (계좌 통화)
// 금액(예수금·평가금)은 계좌 통화로 반올림, 평단가·보유수량은 원본 그대로
public record AccountLedger(
        Currency currency,                      // 계좌 통화
        BigDecimal deposit,                     // 원장 예수금 합 (ARCHIVED 제외)
        @Nullable BigDecimal evaluation,        // 원장 보유 × 현재가 합 (ARCHIVED 제외, 시세 누락·실패면 null)
        Map<UUID, StrategyLedger> strategies    // 전략 ID → 그 전략의 최신 원장
) {
    public AccountLedger {
        strategies = Map.copyOf(strategies);
    }

    // 전략 하나의 최신 원장 — 원장이 없으면 보유·예수금 0, 평단가 null. 관리자 계좌 목록 응답으로 그대로 나간다
    @Schema(name = "AdminStrategyLedgerResponse")
    @NullMarked // 패키지에 NullMarked 기본값이 없어 타입에 직접 건다 — @Nullable이 아닌 컴포넌트는 OpenAPI required
    public record StrategyLedger(
            @Schema(description = "보유 수량 (원장 없음이면 0)")
            BigDecimal holdings,
            @Schema(description = "평단가 (원장 없음·보유 0이면 null)")
            @Nullable BigDecimal avgPrice,
            @Schema(description = "원장 예수금 (원장 없음이면 0)")
            BigDecimal deposit,
            @Schema(description = "평가금 — 보유 × 현재가 (보유 0이면 0, 시세 조회 실패·누락이면 null)")
            @Nullable BigDecimal evaluation
    ) {}
}
