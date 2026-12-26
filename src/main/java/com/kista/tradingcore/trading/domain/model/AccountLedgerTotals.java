package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.kernel.Currency;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;

// 계좌 원장 합산 — ARCHIVED 제외 전략들의 최신 원장 기준 (계좌 통화). 이 record가 그대로 응답이라 필드를 바꾸면 API가 바뀐다
@Schema(name = "AccountLedgerTotalsResponse")
@NullMarked // 패키지에 NullMarked 기본값이 없어 타입에 직접 건다 — @Nullable이 아닌 컴포넌트는 OpenAPI required
public record AccountLedgerTotals(
        @Schema(description = "계좌 통화", example = "USD")
        Currency currency,
        @Schema(description = "예수금 (전략 합산) — ARCHIVED 제외 전략들의 최신 원장 예수금 합")
        BigDecimal deposit,
        @Schema(description = "평가금 (전략 합산) — 원장 보유 × 현재가 합 (시세 조회 실패·누락이면 null)")
        @Nullable BigDecimal evaluation,
        @Schema(description = "미배정 현금 — 주문 가능 현금 − 원장 예수금 합 (모의계좌·조회 실패면 null)")
        @Nullable BigDecimal unassignedCash
) {}
