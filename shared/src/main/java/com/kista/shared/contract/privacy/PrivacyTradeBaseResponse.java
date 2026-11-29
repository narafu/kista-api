package com.kista.shared.contract.privacy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

// PRIVACY 기준 매매표 마스터 + 주문 명세 — trading-core 내부 API(/api/internal/privacy/trade-bases) 응답
public record PrivacyTradeBaseResponse(
        UUID id,                             // 마스터 ID
        LocalDate releaseDate,               // DB release_date 원본 (KST 변환 없음)
        String ticker,                       // 종목 (SOXL)
        BigDecimal currentCycleStart,        // 기준가
        BigDecimal currentCycleRealizedPnl,  // 사이클 실현 수익($)
        @Nullable BigDecimal avgPrice,                 // 평단가 (nullable)
        int holdings,                        // 보유 수량
        List<OrderLine> orders,              // 주문 명세
        @Nullable Boolean cycleBoundary,     // 직전 발표 대비 사이클 시작금액이 달라진 날 (목록 조회에서만, 단건은 null)
        @Nullable Boolean yearlyReset        // 그 해 첫 사이클 경계이면서 시작금액 1만 달러 (목록 조회에서만, 단건은 null)
) {
    // 단건 경로(플래그 없음)용
    public PrivacyTradeBaseResponse(UUID id, LocalDate releaseDate, String ticker, BigDecimal currentCycleStart,
                                    BigDecimal currentCycleRealizedPnl, @Nullable BigDecimal avgPrice, int holdings,
                                    List<OrderLine> orders) {
        this(id, releaseDate, ticker, currentCycleStart, currentCycleRealizedPnl, avgPrice, holdings, orders, null, null);
    }

    public record OrderLine(
            UUID id,             // 주문 명세 ID
            String direction,    // BUY / SELL
            String orderType,    // LOC / MOC / LIMIT
            BigDecimal price,    // 주문 가격
            @Nullable Integer quantity     // 주문 수량 (nullable)
    ) {}
}
