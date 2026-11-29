package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.platform.page.KeysetCursor;
import org.jspecify.annotations.Nullable;

import java.time.LocalDate;
import java.util.UUID;

// DCA 회차 이력 keyset 조회 조건 — 정렬은 trade_date DESC, 규칙 순위 ASC, id DESC
public record DcaExecutionPageQuery(
        UUID strategyId,                     // 대상 전략
        DcaExecutionFilter filter,           // 조회 필터
        @Nullable LocalDate cursorTradeDate, // 커서 행의 trade_date (첫 페이지는 null)
        @Nullable Integer cursorRank,        // 커서 행의 규칙 순위 (첫 페이지는 null)
        @Nullable UUID cursorId,             // 커서 행의 id (첫 페이지는 null)
        int limit                            // hasMore 판정용 size+1
) {

    // 현재 버전에 없는(삭제된) 규칙의 순위 — 같은 거래일 안에서 맨 뒤
    public static final int RANK_REMOVED = Integer.MAX_VALUE;

    // 불투명 커서(tradeDate|rank|id)를 풀어 조회 조건을 만든다 — 형식 오류는 IAE
    public static DcaExecutionPageQuery of(UUID strategyId, DcaExecutionFilter filter, @Nullable String cursor, int limit) {
        if (cursor == null) {
            return new DcaExecutionPageQuery(strategyId, filter, null, null, null, limit);
        }
        return KeysetCursor.decode(cursor, 3, p -> new DcaExecutionPageQuery(strategyId, filter,
                LocalDate.parse(p.get(0)), Integer.parseInt(p.get(1)), UUID.fromString(p.get(2)), limit));
    }

    // 마지막 행과 그 규칙 순위로 다음 페이지 커서 생성 — tradeDate|rank|id
    public static String cursorOf(DcaExecution e, int rank) {
        return KeysetCursor.encode(e.tradeDate().toString(), Integer.toString(rank), e.id().toString());
    }
}
