package com.kista.api.market.application.port.output;

import com.kista.api.market.domain.model.FearGreedRating;
import com.kista.api.market.domain.model.FearGreedScore;
import org.jspecify.annotations.Nullable;

import java.time.Instant;

// CNN Fear & Greed Index API
public interface CnnFearGreedPort {
    // observedAt: CNN이 밝힌 값의 기준 시각 — 응답에 없거나 해석할 수 없으면 null
    record CnnFearGreedData(FearGreedScore score, FearGreedRating rating, @Nullable Instant observedAt) {}

    // 범위 밖 점수·빈 응답이면 예외
    CnnFearGreedData fetch();
}
