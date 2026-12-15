package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.kernel.Currency;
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

    // 전략 하나의 최신 원장 — 원장이 없으면 보유·예수금 0, 평단가 null
    public record StrategyLedger(
            BigDecimal holdings,                // 보유 수량
            @Nullable BigDecimal avgPrice,      // 평단가 (원장 없음·보유 0이면 null)
            BigDecimal deposit,                 // 원장 예수금
            @Nullable BigDecimal evaluation     // 보유 × 현재가 (보유 0이면 0, 시세 누락·실패면 null)
    ) {}
}
