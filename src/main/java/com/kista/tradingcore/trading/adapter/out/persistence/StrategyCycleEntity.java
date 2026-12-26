package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.shared.platform.persistence.BaseCreatedAtEntity;
import com.kista.tradingcore.matching.domain.model.VrRolloverHoldReason;
import jakarta.persistence.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.UuidGenerator;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

// 상세 값은 저장 경로가 따로 갱신한다 — 바뀐 컬럼만 UPDATE해 같은 행의 다른 값을 옛 값으로 덮지 않는다
@Entity
@DynamicUpdate
@Table(name = "strategy_cycle", schema = "trading")
@Getter
@Setter(AccessLevel.PACKAGE)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class StrategyCycleEntity extends BaseCreatedAtEntity {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7) // 시간순 UUID v7 — 인덱스 끝에 append
    @Column(columnDefinition = "UUID")
    private UUID id;

    @Column(name = "strategy_id", nullable = false, columnDefinition = "UUID")
    private UUID strategyId; // FK → strategy.id (ON DELETE CASCADE)

    @Column(name = "strategy_version_id", nullable = false, columnDefinition = "UUID")
    private UUID strategyVersionId; // FK → strategy_version.id (ON DELETE CASCADE)

    @Column(name = "start_amount", nullable = false, precision = 20, scale = 2)
    private BigDecimal startAmount; // 사이클 개장 총자산 (USD)

    @Column(name = "end_amount", precision = 20, scale = 2)
    private BigDecimal endAmount; // 사이클 종료 총자산 (USD, 진행 중이면 null)

    @Column(name = "start_date", nullable = false)
    private LocalDate startDate; // 사이클 시작일자 (KST)

    @Column(name = "end_date")
    private LocalDate endDate; // 사이클 종료일자 (KST, 진행 중이면 null)

    // ADD COLUMN이 맨 뒤에 붙으므로 DB 컬럼 순서에 맞춰 마지막에 둔다
    @Column(name = "open_amount", nullable = false, precision = 20, scale = 2)
    private BigDecimal openAmount; // 사이클 개장 시가 평가금 (USD, 통계 원금·실현 기준)

    // VR 사이클 상세 — VR이 아니면 null
    @Column(name = "vr_value", precision = 20, scale = 2)
    private BigDecimal vrValue; // VR 사이클 기준값(V) — null: VR 상세 없음

    @Column(name = "vr_gradient")
    private Integer vrGradient; // VR 사이클 기울기

    @Column(name = "vr_pool_limit_rate", precision = 6, scale = 2)
    private BigDecimal vrPoolLimitRate; // VR 사이클에 고정된 pool 상한 비율

    @Column(name = "vr_ramp_weeks")
    private Integer vrRampWeeks; // 사이클 시작 시점의 일정상 램프 경과 주수 — null: 기록 전 사이클

    @Enumerated(EnumType.STRING)
    @Column(name = "vr_rollover_hold_reason", length = 20)
    private VrRolloverHoldReason vrRolloverHoldReason; // 마지막으로 알린 롤오버 보류 사유 — null: 보류된 적 없음
}
