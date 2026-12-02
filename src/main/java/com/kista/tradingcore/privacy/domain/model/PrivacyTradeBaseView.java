package com.kista.tradingcore.privacy.domain.model;

import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

// 관리자 조회 전용 — 마스터(기준 매매표) + 주문 명세 묶음
public record PrivacyTradeBaseView(
        UUID id,
        LocalDate releaseDate,               // DB release_date 원본 (KST 변환 없음)
        String ticker,                       // 종목 (SOXL)
        BigDecimal currentCycleStart,        // 기준가
        BigDecimal currentCycleRealizedPnl,  // 사이클 실현 수익($)
        BigDecimal avgPrice,                 // 평단가 (nullable)
        int holdings,                        // 보유 수량
        List<OrderLine> orders,
        @Nullable Boolean cycleBoundary,     // 직전 발표 대비 사이클 시작금액 변경일 (목록 조회에서만, 단건은 null)
        @Nullable Boolean yearlyReset        // 그 해 첫 사이클 경계이면서 시작금액 1만 달러 (목록 조회에서만, 단건은 null)
) {
    // 단건 경로(플래그 없음)용
    public PrivacyTradeBaseView(UUID id, LocalDate releaseDate, String ticker, BigDecimal currentCycleStart,
                                BigDecimal currentCycleRealizedPnl, BigDecimal avgPrice, int holdings, List<OrderLine> orders) {
        this(id, releaseDate, ticker, currentCycleStart, currentCycleRealizedPnl, avgPrice, holdings, orders, null, null);
    }

    public record OrderLine(
            UUID id,
            OrderDirection direction, // BUY / SELL
            OrderType orderType,       // LOC / MOC / LIMIT
            BigDecimal price,    // 주문 가격
            Integer quantity     // 주문 수량 (nullable)
    ) {
    }
}
