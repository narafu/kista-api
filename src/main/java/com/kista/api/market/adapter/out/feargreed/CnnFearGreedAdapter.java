package com.kista.api.market.adapter.out.feargreed;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.kista.api.market.application.port.output.CnnFearGreedPort;
import com.kista.api.market.domain.model.FearGreedRating;
import com.kista.api.market.domain.model.FearGreedScore;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;

// https://production.dataviz.cnn.io/index/fearandgreed/graphdata — CNN Fear & Greed Index
@Slf4j
@Component
@RequiredArgsConstructor
class CnnFearGreedAdapter implements CnnFearGreedPort {

    private static final String URL = "https://production.dataviz.cnn.io/index/fearandgreed/graphdata";

    private final RestClient fearGreedRestClient;

    @Override
    public CnnFearGreedData fetch() {
        CnnResponse response = fearGreedRestClient.get().uri(URL).retrieve().body(CnnResponse.class);
        if (response == null || response.fearAndGreed() == null || response.fearAndGreed().score() == null) {
            throw new IllegalStateException("CNN Fear & Greed Index API 응답이 비어있음");
        }
        CnnFearAndGreed data = response.fearAndGreed();
        FearGreedScore score = FearGreedScore.of(data.score()); // 0~100 밖이면 IAE — 저장하지 않는다
        FearGreedRating rating = FearGreedRating.fromLabelOrScore(data.rating(), score);
        if (!rating.name().equals(normalized(data.rating()))) {
            log.warn("CNN F&G 등급 라벨을 해석하지 못해 점수로 정함: label={}, score={}, rating={}", data.rating(), score.value(), rating);
        }
        Instant observedAt = parseTimestamp(data.timestamp());
        log.debug("CNN F&G: score={}, rating={}, observedAt={}", score.value(), rating, observedAt);
        return new CnnFearGreedData(score, rating, observedAt);
    }

    private static String normalized(@Nullable String label) {
        return label == null ? "" : label.trim().toUpperCase().replace(' ', '_');
    }

    // 값 기준 시각 — 형식이 바뀌어도 수집은 계속되도록 해석 실패는 null
    private static @Nullable Instant parseTimestamp(@Nullable String timestamp) {
        if (timestamp == null || timestamp.isBlank()) return null;
        try {
            return OffsetDateTime.parse(timestamp.trim()).toInstant();
        } catch (DateTimeParseException e) {
            log.warn("CNN F&G timestamp 해석 실패: {}", timestamp);
            return null;
        }
    }

    // CNN API 응답 구조 (fear_and_greed 블록만 사용)
    record CnnResponse(@JsonProperty("fear_and_greed") @Nullable CnnFearAndGreed fearAndGreed) {}

    record CnnFearAndGreed(
            @JsonProperty("score") @Nullable Double score,
            @JsonProperty("rating") @Nullable String rating,
            @JsonProperty("timestamp") @Nullable String timestamp // 값 기준 시각(ISO-8601) — 실응답 형식은 확인 못 함, 없으면 null
    ) {}
}
