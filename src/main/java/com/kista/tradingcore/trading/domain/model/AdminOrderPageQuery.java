package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.kernel.OrderDirection;
import org.jspecify.annotations.Nullable;

import java.time.LocalDate;
import java.util.UUID;

// 관리자 전체 주문 keyset 조회 조건 — 정렬은 trade_date DESC, id DESC. 필터는 null이면 미적용
public record AdminOrderPageQuery(
        @Nullable LocalDate from,        // 거래일 하한(포함)
        @Nullable LocalDate to,          // 거래일 상한(포함)
        @Nullable UUID userId,           // 계좌 소유자
        @Nullable UUID accountId,        // 계좌
        @Nullable UUID strategyId,       // 전략(사이클 경유)
        @Nullable OrderDirection direction, // 방향
        @Nullable OrderStatus status,    // 주문 상태
        @Nullable LocalDate cursorTradeDate, // 커서 행의 trade_date (첫 페이지는 null)
        @Nullable UUID cursorId,         // 커서 행의 id (첫 페이지는 null)
        @Nullable Integer limit          // null이면 전량
) {
    // 커서 값은 둘 다 있거나 둘 다 없어야 한다 — 반쪽 커서는 null 바인딩으로 SQL 오류가 난다
    public AdminOrderPageQuery {
        if ((cursorTradeDate == null) != (cursorId == null)) {
            throw new IllegalArgumentException("커서 값이 올바르지 않습니다.");
        }
    }
}
