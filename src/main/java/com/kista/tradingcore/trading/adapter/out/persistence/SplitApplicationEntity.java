package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.shared.platform.persistence.BaseAuditEntity;
import com.kista.tradingcore.trading.domain.model.SplitApplicationStatus;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.UuidGenerator;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

// 읽기 전용 매핑 — 삽입·상태 변경은 조건부 native SQL이 한다
@Entity
@Table(name = "strategy_split_application", schema = "trading")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class SplitApplicationEntity extends BaseAuditEntity {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7) // 시간순 UUID v7
    @Column(columnDefinition = "UUID")
    private UUID id; // PK

    @Column(name = "strategy_id", nullable = false, columnDefinition = "UUID")
    private UUID strategyId; // FK → strategy.id (ON DELETE CASCADE)

    @Column(name = "stock_split_id", nullable = false, columnDefinition = "UUID")
    private UUID stockSplitId; // FK → stock_split.id (ON DELETE RESTRICT)

    @Column(name = "strategy_cycle_id", columnDefinition = "UUID")
    private UUID strategyCycleId; // 반영 사이클

    @Column(name = "cycle_position_id", columnDefinition = "UUID")
    private UUID cyclePositionId; // FK → cycle_position.id (ON DELETE CASCADE)

    @Column(name = "cash_in_lieu", precision = 20, scale = 2)
    private BigDecimal cashInLieu; // 끝수 정산 현금

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private SplitApplicationStatus status; // 반영 상태

    @Column(name = "before_holdings", precision = 20, scale = 8)
    private BigDecimal beforeHoldings; // 반영 전 보유 수량

    @Column(name = "before_avg_price", precision = 20, scale = 2)
    private BigDecimal beforeAvgPrice; // 반영 전 평단

    @Column(name = "before_closing_price", precision = 12, scale = 2)
    private BigDecimal beforeClosingPrice; // 반영 전 종가

    @Column(name = "applied_holdings", precision = 20, scale = 8)
    private BigDecimal appliedHoldings; // 반영 보유 수량

    @Column(name = "applied_avg_price", precision = 20, scale = 2)
    private BigDecimal appliedAvgPrice; // 반영 평단

    @Column(name = "applied_closing_price", precision = 12, scale = 2)
    private BigDecimal appliedClosingPrice; // 반영 종가

    @Column(name = "applied_by", columnDefinition = "UUID")
    private UUID appliedBy; // 반영한 사용자

    @Column(name = "applied_at")
    private Instant appliedAt; // 반영 시각
}
