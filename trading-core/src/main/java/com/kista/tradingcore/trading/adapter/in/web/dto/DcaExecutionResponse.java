package com.kista.tradingcore.trading.adapter.in.web.dto;

import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.trading.domain.model.DcaExecution;
import com.kista.tradingcore.trading.domain.model.DcaExecutionRow;
import com.kista.tradingcore.trading.domain.model.Order;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

// DCA 회차 이력 한 행 응답 (spec 7.3) — 규칙 키·방향은 기록 시점 값이라 항상 채운다
public record DcaExecutionResponse(
        String ruleKey, OrderDirection direction,
        LocalDate kstTradeDate, LocalDate usSessionDate, String status, @Nullable String skipReason, @Nullable String detail,
        @Nullable BigDecimal referencePrice, @Nullable BigDecimal quantity,
        @Nullable OrderSummary order
) {

    public record OrderSummary(UUID id, String status, @Nullable BigDecimal filledQuantity, @Nullable BigDecimal filledPrice) {}

    public static DcaExecutionResponse from(DcaExecutionRow r) {
        DcaExecution e = r.execution();
        Order o = r.order();
        return new DcaExecutionResponse(e.ruleKey(), e.direction(), e.tradeDate(), r.usSessionDate(), e.status().name(),
                e.skipReason() == null ? null : e.skipReason().name(), e.detail(), e.referencePrice(), e.quantity(),
                o == null ? null : new OrderSummary(o.id(), o.status().name(), o.filledQuantity(), o.filledPrice()));
    }
}
