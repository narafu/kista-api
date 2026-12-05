package com.kista.tradingcore.trading.domain.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

// 사이클 종료 후 자동 재등록 정책 — Strategy 도메인 nested enum(CycleSeedType)에서 shared.kernel로 이관(constraints.md "User/Account/Strategy 공유 enum").
// 상수명 byte-identical 유지 필수 — StrategyEntity.cycle_seed_type @Enumerated(STRING) DB 컬럼과 직결.
@Getter
@RequiredArgsConstructor
public enum StrategyCycleSeedType {
    NONE("연속 안 함"), // holdings 0 → 전략 PAUSE
    MAINTAIN("투자금 유지"), // 종료 후 동일 initialDeposit으로 재등록
    MAX("투자금 MAX");    // 종료 후 마지막 deposit을 initialDeposit으로 재등록

    private final String label; // 한국어 표시 이름
}
