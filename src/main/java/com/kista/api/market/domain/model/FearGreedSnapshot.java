package com.kista.api.market.domain.model;

import java.time.Instant;
import java.util.UUID;

// 공포탐욕지수 시점별 스냅샷(CNN은 DB, CRYPTO는 alternative.me 응답)
public record FearGreedSnapshot(
        UUID id,
        String source,         // FearGreedSource.name()
        Instant snapshotDate,  // 수집 시각
        int value,             // 0-100
        FearGreedRating rating,
        Instant createdAt
) {
    // 신규 저장용 — id·createdAt은 DB가 생성
    public static FearGreedSnapshot of(
            String source,
            Instant snapshotDate,
            int value,
            FearGreedRating rating
    ) {
        return new FearGreedSnapshot(null, source, snapshotDate, value, rating, null);
    }
}
