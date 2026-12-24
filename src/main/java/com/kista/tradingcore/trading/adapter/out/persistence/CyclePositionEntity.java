package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.shared.platform.persistence.BaseCreatedAtEntity;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.UuidGenerator;

import java.math.BigDecimal;
import java.util.UUID;

// 상세 값은 저장 경로가 따로 갱신한다 — 바뀐 컬럼만 UPDATE해 같은 행의 다른 값을 옛 값으로 덮지 않는다
@Entity
@DynamicUpdate
@Table(name = "cycle_position", schema = "trading")
@Getter
@Setter(AccessLevel.PACKAGE)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class CyclePositionEntity extends BaseCreatedAtEntity {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7) // 시간순 UUID v7 — 인덱스 끝에 append
    @Column(columnDefinition = "UUID")
    private UUID id;

    @Column(name = "strategy_cycle_id", nullable = false, columnDefinition = "UUID")
    private UUID strategyCycleId; // FK → strategy_cycle.id (ON DELETE CASCADE)

    @Column(name = "deposit", nullable = false, precision = 20, scale = 2)
    private BigDecimal deposit; // 통합주문가능금액 (매매 공식 B 기준)

    @Column(name = "closing_price", precision = 12, scale = 2)
    private BigDecimal closingPrice; // 종가

    @Column(name = "avg_price", precision = 20, scale = 2)
    private BigDecimal avgPrice; // 평균 매입 단가 (holdings=0이면 null)

    @Column(name = "holdings", nullable = false, precision = 20, scale = 8)
    private BigDecimal holdings; // 보유 수량 (소수 가능)

    @Column(name = "reverse_mode")
    private Boolean reverseMode; // INFINITE 리버스모드 — null: 상세 없는 행(수동 보정·다른 종류)
}
