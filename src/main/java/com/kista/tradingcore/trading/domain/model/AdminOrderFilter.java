package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.kernel.OrderDirection;
import org.jspecify.annotations.Nullable;

import java.time.LocalDate;
import java.util.UUID;

// 관리자 거래 내역 필터 — 전부 선택(생략하면 조건 없음, 서버 기본값 없음)
public record AdminOrderFilter(
        @Nullable LocalDate from,           // 거래일 하한(포함)
        @Nullable LocalDate to,             // 거래일 상한(포함)
        @Nullable UUID userId,              // 계좌 소유자
        @Nullable UUID accountId,           // 계좌
        @Nullable UUID strategyId,          // 전략(사이클 경유)
        @Nullable OrderDirection direction, // 방향
        @Nullable OrderStatus status        // 주문 상태
) {
    public AdminOrderFilter {
        if (from != null && to != null && from.isAfter(to)) {
            throw new IllegalArgumentException("시작일은 종료일보다 늦을 수 없습니다.");
        }
    }
}
