package com.kista.tradingcore.trading.domain.model;

import lombok.Getter;
import lombok.RequiredArgsConstructor;

// 전략 실행 상태 — Strategy 도메인 nested enum(Status)에서 shared.kernel로 이관(constraints.md "User/Account/Strategy 공유 enum").
// 상수명 byte-identical 유지 필수 — StrategyEntity.status @Enumerated(STRING) DB 컬럼과 직결.
@Getter
@RequiredArgsConstructor
public enum StrategyStatus {
    ACTIVE("운영중"),  // 매매 스케쥴링 실행 중
    PAUSED("일시중지"), // 매매 중지 (스케쥴링 제외)
    ARCHIVED("종료됨(기록 보관)"); // 보관 — 종료 상태(한 방향, 해제 없음)

    private final String label; // 한국어 표시 이름
}
