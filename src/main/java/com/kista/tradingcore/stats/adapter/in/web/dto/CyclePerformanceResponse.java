package com.kista.tradingcore.stats.adapter.in.web.dto;

import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.stats.domain.model.CyclePerformance;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

// 사이클 성과 한 행 응답
public record CyclePerformanceResponse(
        UUID cycleId,                     // 사이클 ID
        UUID accountId,                   // 계좌 ID
        String strategyType,              // 전략 유형
        @Nullable String ticker,          // 종목 (없으면 null)
        LocalDate startDate,              // 시작일
        @Nullable LocalDate endDate,      // 종료일 (진행 중이면 null)
        @Nullable BigDecimal pnl,         // 손익 (진행 중 + 스냅샷 없으면 null)
        @Nullable BigDecimal returnRate,  // 수익률 (손익이 없거나 원금이 0 이하면 null)
        Currency currency                 // 계좌 통화 — pnl 금액 단위
) {
    public static CyclePerformanceResponse from(CyclePerformance p) {
        return new CyclePerformanceResponse(p.cycleId(), p.accountId(), p.strategyType().name(),
                p.ticker() != null ? p.ticker().name() : null,
                p.startDate(), p.endDate(), p.pnl(), p.returnRate(), p.currency());
    }
}
