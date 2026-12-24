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
@Table(name = "strategy_version", schema = "trading")
@Getter
@Setter(AccessLevel.PACKAGE)
@NoArgsConstructor(access = AccessLevel.PROTECTED)
class StrategyVersionEntity extends BaseCreatedAtEntity {

    @Id
    @UuidGenerator(style = UuidGenerator.Style.VERSION_7) // 시간순 UUID v7 — 인덱스 끝에 append
    @Column(columnDefinition = "UUID")
    private UUID id;

    @Column(name = "strategy_id", nullable = false, columnDefinition = "UUID")
    private UUID strategyId; // FK → strategy.id

    @Column(name = "version_no", nullable = false)
    private int versionNo; // 전략 내 버전 번호

    // 종류별 상세 — 해당 종류가 아니면 null
    @Column(name = "division_count")
    private Integer divisionCount; // INFINITE 분할 수 — null: INFINITE 상세 없음

    @Column(name = "interval_weeks")
    private Integer intervalWeeks; // VR 리밸런싱 주기 (주) — null: VR 상세 없음

    @Column(name = "band_width", precision = 20, scale = 2)
    private BigDecimal bandWidth; // VR 밴드 폭

    @Column(name = "recurring_amount")
    private Integer recurringAmount; // VR 정기 적립금액

    @Column(name = "initial_gradient")
    private Integer initialGradient; // 램프 시작 시점(경과 0주)의 gradient(G) 값

    @Column(name = "g_grace_weeks")
    private Integer gGraceWeeks; // gradient 램프 유예 주수

    @Column(name = "g_step_weeks")
    private Integer gStepWeeks; // gradient 램프 단계 주기(주)

    @Column(name = "g_max")
    private Integer gMax; // gradient 램프 상한값

    @Column(name = "initial_pool_limit_rate", precision = 6, scale = 2)
    private BigDecimal initialPoolLimitRate; // 램프 시작 시점(경과 0주)의 poolLimitRate 값

    @Column(name = "p_grace_weeks")
    private Integer pGraceWeeks; // poolLimitRate 램프 유예 주수

    @Column(name = "p_step_weeks")
    private Integer pStepWeeks; // poolLimitRate 램프 단계 주기(주)

    @Column(name = "pool_limit_floor", precision = 6, scale = 2)
    private BigDecimal poolLimitFloor; // poolLimitRate 램프 하한값
}
