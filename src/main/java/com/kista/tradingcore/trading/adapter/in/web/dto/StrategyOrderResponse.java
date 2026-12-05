package com.kista.tradingcore.trading.adapter.in.web.dto;

import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.tradingcore.trading.domain.model.Order;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

@Schema(description = "전략 주문 내역 항목")
public record StrategyOrderResponse(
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
) {
    public static StrategyOrderResponse from(Order o) {
        return new StrategyOrderResponse(
                o.id(), o.tradeDate(),
                o.direction(), o.orderType(),
                o.quantity(), o.price(), o.status(),
                o.filledQuantity(), o.filledPrice()
        );
    }
}
