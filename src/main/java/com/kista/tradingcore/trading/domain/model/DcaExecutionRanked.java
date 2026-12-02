package com.kista.tradingcore.trading.domain.model;

// 회차 이력 조회 한 행 — 회차와 쿼리가 계산한 규칙 순위(커서 순위의 단일 출처)
public record DcaExecutionRanked(
        DcaExecution execution, // 회차 판정 결과
        int rank                // 현재 버전 규칙 순위 (삭제된 규칙은 RANK_REMOVED)
) {}
