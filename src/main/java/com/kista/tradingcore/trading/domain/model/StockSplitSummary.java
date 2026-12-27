package com.kista.tradingcore.trading.domain.model;

import org.jspecify.annotations.Nullable;

import java.time.Instant;

// 관리자 화면용 분할 1건과 반영 현황
public record StockSplitSummary(
        StockSplit split,              // 분할
        @Nullable Instant effectiveAt, // 반영할 수 있는 시각 — 분할일 직전 거래 세션의 마감 (그 날짜의 캘린더가 없으면 null)
        int pendingCount,              // 반영해야 하는데 아직 반영하지 않은 전략 수 (해제한 분할은 0)
        int appliedCount               // 반영한 전략 수
) {}
