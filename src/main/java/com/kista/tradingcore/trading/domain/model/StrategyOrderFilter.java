package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import org.jspecify.annotations.Nullable;

import java.time.LocalDate;

// 전략 주문 내역 필터 — 전부 선택(생략하면 조건 없음, 서버 기본값 없음)
public record StrategyOrderFilter(
        @Nullable LocalDate from,           // 매매일 하한(포함)
        @Nullable LocalDate to,             // 매매일 상한(포함)
        @Nullable OrderDirection direction, // 방향
        @Nullable OrderType orderType,      // 주문 유형
        @Nullable OrderStatus status,       // 주문 상태
        boolean hasFill                     // true면 체결 수량이 있는 주문만 — 부분 체결과 체결 뒤 취소된 주문도 포함
) {
    public StrategyOrderFilter {
        if (from != null && to != null && from.isAfter(to)) {
            throw new IllegalArgumentException("시작일은 종료일보다 늦을 수 없습니다.");
        }
    }
}
