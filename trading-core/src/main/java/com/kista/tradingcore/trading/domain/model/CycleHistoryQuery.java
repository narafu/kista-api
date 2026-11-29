package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.platform.page.KeysetCursor;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.UUID;

// 사이클 포지션 이력 keyset 조회 조건 — 정렬은 created_at DESC, id DESC
public record CycleHistoryQuery(
        Instant from,                   // 하한(포함)
        Instant toExclusive,            // 상한(미포함) — 매 페이지 적용
        @Nullable Instant afterCreatedAt, // 커서 행의 created_at (첫 페이지는 null)
        @Nullable UUID afterId,           // 커서 행의 id (첫 페이지는 null)
        int limit                       // hasMore 판정용 size+1
) {

    // 불투명 커서를 풀어 조회 조건을 만든다 — 형식 오류는 IAE
    public static CycleHistoryQuery of(Instant from, Instant toExclusive, @Nullable String cursor, int limit) {
        if (cursor == null) {
            return new CycleHistoryQuery(from, toExclusive, null, null, limit);
        }
        return KeysetCursor.decode(cursor, 2, p ->
                new CycleHistoryQuery(from, toExclusive, Instant.parse(p.getFirst()), UUID.fromString(p.getLast()), limit));
    }

    // 마지막 행으로 다음 페이지 커서 생성 — createdAt|id
    public static String cursorOf(CyclePositionHistoryEntry e) {
        return KeysetCursor.encode(e.createdAt().toString(), e.id().toString());
    }
}
