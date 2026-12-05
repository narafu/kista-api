package com.kista.api.admin.domain.model;

import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.trading.domain.model.Order;
import org.jspecify.annotations.NullMarked;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

// 관리자 거래내역의 주문 1건
@NullMarked // 패키지에 NullMarked 기본값이 없어 타입에 직접 건다
public record OrderResponse(
        UUID id,                    // PK
        UUID accountId,             // FK → accounts.id
        UUID strategyCycleId,       // FK → strategy_cycle.id
        LocalDate tradeDate,        // 거래일 (KST)
        StrategyTicker ticker,      // 거래 종목
        OrderType orderType,        // 주문 유형 (LOC/MOC/LIMIT)
        OrderTiming timing,         // 접수 시점
        OrderDirection direction,   // 매수/매도 방향
        String orderLeg,            // 전략 주문 다리 식별자
        BigDecimal quantity,        // 주문 수량 (정수 값)
        BigDecimal price,           // 주문 가격
        OrderStatus status,         // 주문 상태
        @Nullable String externalOrderId,     // 증권사 부여 주문 번호
        @Nullable BigDecimal filledQuantity,  // 체결 수량 (null=미확인)
        @Nullable BigDecimal filledPrice      // 체결 가중평균가 (null=미체결)
) {
    // 도메인 Order → 관리자 응답용 주문
    public static OrderResponse from(Order o) {
        return new OrderResponse(o.id(), o.accountId(), o.strategyCycleId(), o.tradeDate(), o.ticker(),
                o.orderType(), o.timing(), o.direction(), o.orderLeg(), o.quantity(), o.price(),
                o.status(), o.externalOrderId(), o.filledQuantity(), o.filledPrice());
    }
}
