package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

// 전략 주문 내역 한 행 — 조회가 만든 이 record가 그대로 응답이라 필드를 바꾸면 API가 바뀐다
@Schema(name = "StrategyOrderResponse", description = "전략 주문 내역 항목")
@NullMarked // 응답으로 그대로 나간다 — @Nullable이 아닌 컴포넌트는 OpenAPI required
public record StrategyOrderView(
        @Schema(description = "주문 고유 ID")
        UUID id,
        @Schema(description = "매매일 (KST 기준)")
        LocalDate tradeDate,
        @Schema(description = "매수/매도 방향", example = "BUY")
        OrderDirection direction,
        @Schema(description = "주문 유형", example = "LOC")
        OrderType orderType,
        @Schema(description = "주문 수량")
        BigDecimal quantity,
        @Schema(description = "주문 가격")
        BigDecimal price,
        @Schema(description = "주문 상태", example = "PLACED")
        OrderStatus status,
        @Schema(description = "체결 수량 (미체결이면 null)")
        @Nullable BigDecimal filledQuantity,
        @Schema(description = "체결 가격 (미체결이면 null)")
        @Nullable BigDecimal filledPrice
) {}
