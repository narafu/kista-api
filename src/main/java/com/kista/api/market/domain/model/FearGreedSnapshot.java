package com.kista.api.market.domain.model;

import java.time.Instant;
import java.util.UUID;

// CNN 공포탐욕지수 시점별 스냅샷
public record FearGreedSnapshot(
        UUID id,
        String source,         // "CNN"
        Instant snapshotDate,  // 수집 시각
        int value,             // 0-100
        FearGreedRating rating,
        Instant createdAt
) {
    public static final String SOURCE_CNN = "CNN"; // 주식 공포탐욕 출처 — 수집·조회·DCA 백테스트가 같은 값을 쓴다(코인은 CryptoFearGreedAdapter의 CRYPTO)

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
