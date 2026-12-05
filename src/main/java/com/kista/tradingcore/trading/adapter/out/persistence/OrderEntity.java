package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.shared.platform.persistence.BaseAuditEntity;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.StrategyTicker;
import jakarta.persistence.*;
import org.hibernate.annotations.UuidGenerator;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "orders", schema = "trading")
@Getter
@Setter(AccessLevel.PACKAGE) // markPlaced 전용 (status, externalOrderId)
@NoArgsConstructor(access = AccessLevel.PROTECTED) // JPA 전용
class OrderEntity extends BaseAuditEntity {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7) // 시간순 UUID v7 — 인덱스 끝에 append
    @Column(columnDefinition = "UUID")
    private UUID id;

    @Column(name = "account_id", nullable = false, columnDefinition = "UUID")
    private UUID accountId; // FK → accounts.id

    @Column(name = "strategy_cycle_id", nullable = false, columnDefinition = "UUID")
    private UUID strategyCycleId; // FK → strategy_cycle.id (멀티 전략 주문 격리)

    @Column(name = "trade_date", nullable = false)
    private LocalDate tradeDate; // KST 거래일 — DB·도메인 동일 기준 (V28에서 US→KST shift 완료)

    @Enumerated(EnumType.STRING)
    @Column(name = "ticker", nullable = false, length = 20)
    private StrategyTicker ticker;

    @Enumerated(EnumType.STRING)
    @Column(name = "order_type", nullable = false, length = 10)
    private OrderType orderType; // VARCHAR, 네이티브 PostgreSQL ENUM 아님

    @Enumerated(EnumType.STRING)
    @Column(name = "timing", nullable = false, length = 20)
    private OrderTiming timing; // AT_CLOSE(마감 배치) / AT_OPEN(개장 선접수)

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 5)
    private OrderDirection direction;

    @Column(name = "order_leg", nullable = false, length = 50)
    private String orderLeg = Order.UNKNOWN_LEG; // 전략 주문 다리 식별자

    @Column(nullable = false, precision = 12, scale = 2)
    private BigDecimal price;

    @Column(nullable = false, precision = 20, scale = 8)
    private BigDecimal quantity; // 주문 수량 (정수 값, numeric(20,8))

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private OrderStatus status; // PLANNED/PLACED/FILLED/PARTIALLY_FILLED/FAILED/CANCELLED

    @Column(name = "external_order_id", length = 255)
    private String externalOrderId; // PLACED 이후 설정

    @Column(name = "filled_quantity", precision = 20, scale = 8)
    private BigDecimal filledQuantity; // 체결 수량 (null=미확인, 0=미체결)

    @Column(name = "filled_price", precision = 12, scale = 2)
    private BigDecimal filledPrice; // 체결 가중평균가 (null=미체결)
}

