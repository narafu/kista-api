package com.kista.tradingcore.trading.domain.model;

import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

// 분할 1건의 전략별 반영 상태
public record SplitApplication(
        UUID id,                           // PK
        UUID strategyId,                   // 대상 전략
        UUID stockSplitId,                 // 대상 분할
        @Nullable UUID strategyCycleId,    // 반영 사이클
        @Nullable UUID cyclePositionId,    // 반영으로 추가한 포지션 행
        @Nullable BigDecimal cashInLieu,   // 끝수 정산 현금
        SplitApplicationStatus status,     // 반영 상태
        @Nullable SplitValues before,      // 반영 전 값 (APPLIED만)
        @Nullable SplitValues applied,     // 반영 값 (APPLIED만)
        @Nullable UUID appliedBy,          // 반영한 사용자
        @Nullable Instant appliedAt        // 반영 시각
) {}
