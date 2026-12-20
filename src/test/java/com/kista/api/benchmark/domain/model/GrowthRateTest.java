package com.kista.api.benchmark.domain.model;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class GrowthRateTest {

    private record P(LocalDate d, BigDecimal v) {}

    private static P p(String d, String v) {
        return new P(LocalDate.parse(d), v == null ? null : new BigDecimal(v));
    }

    @Test
    void 월_단위_12개월이면_연평균과_기간_상승률을_모두_낸다() {
        GrowthRate r = GrowthRate.byMonths(List.of(p("2025-01-01", "100"), p("2026-01-01", "200")), P::d, P::v);
        assertThat(r.cagr()).isEqualByComparingTo("1.000000");
        assertThat(r.periodReturn()).isEqualByComparingTo("1.000000");
    }

    @Test
    void 일_단위_365일이면_연평균은_365일_기준이다() {
        // 백테스트·비교 요약과 같은 연 일수(365) — 예전 365.25 식과 다르다
        GrowthRate r = GrowthRate.byDays(List.of(p("2025-01-01", "100"), p("2026-01-01", "121")), P::d, P::v);
        assertThat(r.cagr()).isEqualByComparingTo(
                BigDecimal.valueOf(Math.pow(1.21, 365.0 / 365) - 1).setScale(6, RoundingMode.HALF_UP));
        assertThat(r.periodReturn()).isEqualByComparingTo("0.21");
    }

    @Test
    void 일년_미만이면_연평균은_null이고_기간_상승률만_낸다() {
        // 최근 1년 프리셋은 364일이라 연평균이 없다 — 비교 요약과 같은 정책
        GrowthRate days = GrowthRate.byDays(List.of(p("2025-12-21", "100"), p("2026-12-20", "110")), P::d, P::v);
        assertThat(days.cagr()).isNull();
        assertThat(days.periodReturn()).isEqualByComparingTo("0.1");

        GrowthRate months = GrowthRate.byMonths(List.of(p("2026-01-01", "100"), p("2026-12-01", "105")), P::d, P::v);
        assertThat(months.cagr()).isNull();
        assertThat(months.periodReturn()).isEqualByComparingTo("0.05");
    }

    @Test
    void 유효점이_하나면_둘_다_null() {
        // 0 이하·null 값은 유효점에서 제외
        assertThat(GrowthRate.byDays(List.of(p("2025-01-01", "0"), p("2025-06-01", "100"), p("2026-01-01", null)), P::d, P::v))
                .isEqualTo(GrowthRate.NONE);
        assertThat(GrowthRate.byMonths(List.of(p("2025-01-01", "100")), P::d, P::v)).isEqualTo(GrowthRate.NONE);
    }

    @Test
    void 기간이_0이면_둘_다_null() {
        assertThat(GrowthRate.byDays(List.of(p("2025-01-01", "100"), p("2025-01-01", "110")), P::d, P::v)).isEqualTo(GrowthRate.NONE);
        // 월 단위는 같은 달이면 일이 달라도 0
        assertThat(GrowthRate.byMonths(List.of(p("2025-01-01", "100"), p("2025-01-31", "110")), P::d, P::v)).isEqualTo(GrowthRate.NONE);
    }
}
