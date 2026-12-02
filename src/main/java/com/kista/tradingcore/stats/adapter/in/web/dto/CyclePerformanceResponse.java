package com.kista.tradingcore.stats.adapter.in.web.dto;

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
        BigDecimal startAmount,           // 시작 금액
        @Nullable BigDecimal endAmount,   // 종료 금액 (진행 중이면 null)
        @Nullable BigDecimal pnl,         // 손익
        @Nullable BigDecimal returnRate,  // 수익률
        Integer durationDays,             // 기간(일)
        boolean closed                    // 종료 여부
) {
    public static CyclePerformanceResponse from(CyclePerformance p) {
        return new CyclePerformanceResponse(p.cycleId(), p.accountId(), p.strategyType().name(),
                p.ticker() != null ? p.ticker().name() : null,
                p.startDate(), p.endDate(), p.startAmount(), p.endAmount(),
                p.pnl(), p.returnRate(), p.durationDays(), p.closed());
    }
}
