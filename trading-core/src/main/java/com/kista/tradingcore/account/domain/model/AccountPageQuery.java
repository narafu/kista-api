package com.kista.tradingcore.account.domain.model;

import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.StrategyType;
import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.util.UUID;

// 관리자 계좌 목록 keyset 조회 조건 — 정렬은 created_at DESC, id DESC. 필터는 null이면 미적용
public record AccountPageQuery(
        @Nullable UUID userId,              // 소유자
        @Nullable Broker broker,            // 증권사
        @Nullable StrategyType strategyType, // 해당 종류의 전략(삭제 안 됨, 상태 무관)을 가진 계좌
        @Nullable Instant from,             // 생성 시각 하한(포함)
        @Nullable Instant toExclusive,      // 생성 시각 상한(미포함)
        @Nullable Instant cursorCreatedAt,  // 커서 행의 created_at (첫 페이지는 null)
        @Nullable UUID cursorId,            // 커서 행의 id (첫 페이지는 null)
        @Nullable Integer limit             // null이면 전량
) {
    // 커서 값은 둘 다 있거나 둘 다 없어야 한다 — 반쪽 커서는 null 바인딩으로 SQL 오류가 난다
    public AccountPageQuery {
        if ((cursorCreatedAt == null) != (cursorId == null)) {
            throw new IllegalArgumentException("커서 값이 올바르지 않습니다.");
        }
    }
}
