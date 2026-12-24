package com.kista.api.market.domain.model;

import org.jspecify.annotations.Nullable;

import java.time.Instant;

// observedAt: CNN이 밝힌 값의 기준 시각 — 응답에 없거나 해석할 수 없으면 null
public record CnnFearGreedData(FearGreedScore score, FearGreedRating rating, @Nullable Instant observedAt) {}
