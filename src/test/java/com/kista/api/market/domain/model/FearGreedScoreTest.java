package com.kista.api.market.domain.model;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FearGreedScoreTest {

    @Test
    void accepts_bounds_and_rounds_half_up() {
        assertThat(FearGreedScore.of(0).rounded()).isZero();
        assertThat(FearGreedScore.of(100).rounded()).isEqualTo(100);
        assertThat(FearGreedScore.of(64.5).rounded()).isEqualTo(65);
    }

    @Test
    void rejects_out_of_range_and_non_finite() {
        assertThatThrownBy(() -> FearGreedScore.of(100.01)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> FearGreedScore.of(-0.01)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> FearGreedScore.of(Double.NaN)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> FearGreedScore.of(Double.POSITIVE_INFINITY)).isInstanceOf(IllegalArgumentException.class);
    }

    @ParameterizedTest
    @CsvSource({"24,EXTREME_FEAR", "25,FEAR", "44,FEAR", "45,NEUTRAL", "55,NEUTRAL", "56,GREED", "75,GREED", "76,EXTREME_GREED"})
    void rating_from_score_bands(int score, FearGreedRating expected) {
        assertThat(FearGreedRating.fromLabelOrScore(null, FearGreedScore.of(score))).isEqualTo(expected);
    }

    @Test
    void label_wins_over_score_when_known() {
        assertThat(FearGreedRating.fromLabelOrScore("Extreme Greed", FearGreedScore.of(10))).isEqualTo(FearGreedRating.EXTREME_GREED);
    }
}
