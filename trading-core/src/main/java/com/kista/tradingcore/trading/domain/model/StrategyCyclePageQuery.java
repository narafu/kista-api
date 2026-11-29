package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.platform.page.KeysetCursor;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.UUID;

// 사용자 사이클 성과 목록 keyset 조회 조건 — 정렬은 created_at DESC, id DESC
public record StrategyCyclePageQuery(
        UUID userId,                      // 소유 사용자 (계좌 소유로 한정)
        @Nullable StrategyType type,      // 전략 유형
        @Nullable UUID accountId,         // 계좌
        @Nullable StrategyTicker ticker,  // 종목
        @Nullable Boolean closed,         // true=종료·false=진행 중·null=전체 (종료 = end_amount·end_date 둘 다 기록)
        @Nullable Instant afterCreatedAt, // 커서 행의 created_at (첫 페이지는 null)
        @Nullable UUID afterId,           // 커서 행의 id (첫 페이지는 null)
        int limit                         // hasMore 판정용 size+1
) {

    // 불투명 커서(createdAt|id)를 풀어 조회 조건을 만든다 — 형식 오류는 IAE
    public static StrategyCyclePageQuery of(UUID userId, @Nullable StrategyType type, @Nullable UUID accountId,
                                            @Nullable StrategyTicker ticker, @Nullable Boolean closed,
                                            @Nullable String cursor, int limit) {
        if (cursor == null) {
            return new StrategyCyclePageQuery(userId, type, accountId, ticker, closed, null, null, limit);
        }
        return KeysetCursor.decode(cursor, 2, p -> new StrategyCyclePageQuery(userId, type, accountId, ticker, closed,
                Instant.parse(p.getFirst()), UUID.fromString(p.getLast()), limit));
    }

    // 마지막 행으로 다음 페이지 커서 생성 — createdAt|id
    public static String cursorOf(StrategyCycle c) {
        return KeysetCursor.encode(c.createdAt().toString(), c.id().toString());
    }
}
