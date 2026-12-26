package com.kista.api.ops.domain.model;

import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBaseView;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

// PRIVACY 기준 매매표 마스터 + 주문 명세 — trading-core PrivacyTradeBaseView를 admin 응답 조립용으로 옮긴 값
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

    // trading-core 조회 view → admin 응답 입력으로 변환
    public static PrivacyTradeBaseResponse from(PrivacyTradeBaseView v) {
        List<OrderLine> orders = v.orders().stream()
                .map(o -> new OrderLine(o.id(), o.direction(), o.orderType(), o.price(), o.quantity()))
                .toList();
        return new PrivacyTradeBaseResponse(v.id(), v.releaseDate(), v.ticker(), v.currentCycleStart(),
                v.currentCycleRealizedPnl(), v.avgPrice(), v.holdings(), orders, v.cycleBoundary(), v.yearlyReset());
    }

    // 주문 명세 행 — AdminPrivacyBaseResponse.orders로 그대로 나간다
    @Schema(name = "AdminPrivacyBaseOrderLine")
    @NullMarked // 패키지에 NullMarked 기본값이 없어 타입에 직접 건다 — @Nullable이 아닌 컴포넌트는 OpenAPI required
    public record OrderLine(
            @Schema(description = "주문 명세 ID")
            UUID id,
            @Schema(description = "매매 방향", example = "BUY")
            OrderDirection direction,
            @Schema(description = "주문 유형", example = "LOC")
            OrderType orderType,
            @Schema(description = "주문 가격")
            BigDecimal price,
            @Schema(description = "주문 수량 (nullable)")
            @Nullable Integer quantity
    ) {}
}
