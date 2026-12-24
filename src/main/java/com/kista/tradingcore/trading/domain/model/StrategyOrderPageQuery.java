package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.platform.page.KeysetCursor;
import org.jspecify.annotations.Nullable;

import java.time.LocalDate;
import java.util.UUID;

// 전략 주문 내역 keyset 조회 조건 — 정렬은 trade_date DESC, id DESC
public record StrategyOrderPageQuery(
        UUID strategyId,                     // 대상 전략
        StrategyOrderFilter filter,          // 조회 필터
        @Nullable LocalDate cursorTradeDate, // 커서 행의 trade_date (첫 페이지는 null)
        @Nullable UUID cursorId,             // 커서 행의 id (첫 페이지는 null)
        int limit                            // hasMore 판정용 size+1
) {

    // 불투명 커서(tradeDate|id)를 풀어 조회 조건을 만든다 — 형식 오류는 IAE
    public static StrategyOrderPageQuery of(UUID strategyId, StrategyOrderFilter filter, @Nullable String cursor, int limit) {
        if (cursor == null) {
            return new StrategyOrderPageQuery(strategyId, filter, null, null, limit);
        }
        return KeysetCursor.decode(cursor, 2, p -> new StrategyOrderPageQuery(
                strategyId, filter, LocalDate.parse(p.getFirst()), UUID.fromString(p.getLast()), limit));
    }

    // 마지막 행으로 다음 페이지 커서 생성 — tradeDate|id
    public static String cursorOf(StrategyOrderView o) {
        return KeysetCursor.encode(o.tradeDate().toString(), o.id().toString());
    }
}
