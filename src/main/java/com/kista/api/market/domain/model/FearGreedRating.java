package com.kista.api.market.domain.model;

import org.jspecify.annotations.Nullable;

import java.util.Optional;

// 공포탐욕지수 등급
public enum FearGreedRating {
    EXTREME_FEAR,
    FEAR,
    NEUTRAL,
    GREED,
    EXTREME_GREED;

    // API 응답 문자열(대소문자 무관)을 enum으로 변환
    public static FearGreedRating fromLabel(String label) {
        return parse(label).orElseThrow(
                () -> new IllegalArgumentException("알 수 없는 공포탐욕 등급(%s)입니다.".formatted(label)));
    }

    // 응답 라벨 우선, 없거나 모르는 라벨이면 점수 구간(CNN 표기 0~24·25~44·45~55·56~75·76~100)으로 정한다 —
    // 라벨 하나가 바뀌었다고 정상 점수까지 버리지 않도록
    public static FearGreedRating fromLabelOrScore(@Nullable String label, FearGreedScore score) {
        return parse(label).orElseGet(() -> ofScore(score.rounded()));
    }

    static FearGreedRating ofScore(int score) {
        if (score <= 24) return EXTREME_FEAR;
        if (score <= 44) return FEAR;
        if (score <= 55) return NEUTRAL;
        if (score <= 75) return GREED;
        return EXTREME_GREED;
    }

    private static Optional<FearGreedRating> parse(@Nullable String label) {
        if (label == null) return Optional.empty();
        return switch (label.toLowerCase().trim()) {
            case "extreme fear"  -> Optional.of(EXTREME_FEAR);
            case "fear"          -> Optional.of(FEAR);
            case "neutral"       -> Optional.of(NEUTRAL);
            case "greed"         -> Optional.of(GREED);
            case "extreme greed" -> Optional.of(EXTREME_GREED);
            default -> Optional.empty();
        };
    }
}
