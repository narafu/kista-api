package com.kista.api.benchmark.domain.model;

import com.kista.tradingcore.stats.domain.model.ReturnMetrics;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.ToLongBiFunction;

// 원본 시세의 첫·마지막 유효(값>0) 시점 사이 상승률(비율). 기간 상승률은 두 점이 있으면 항상, 연평균(CAGR)은
// ReturnMetrics 연환산 정책(1년 이상)을 따른다 — 벤치마크 비교 요약·백테스트와 같은 기준
public record GrowthRate(@Nullable BigDecimal cagr, @Nullable BigDecimal periodReturn) {

    // 비율 소수 6자리(UI는 % 소수 1자리 표시)
    public static final int SCALE = 6;
    public static final GrowthRate NONE = new GrowthRate(null, null);

    // 일 단위 구간(주간 지수·일별 종가)
    public static <T> GrowthRate byDays(List<T> points, Function<T, LocalDate> date, Function<T, @Nullable BigDecimal> value) {
        return compute(points, date, value, ChronoUnit.DAYS::between, ReturnMetrics::annualizedReturnOverDays);
    }

    // 월 단위 구간(월별 분위 가격) — 연·월만 센다
    public static <T> GrowthRate byMonths(List<T> points, Function<T, LocalDate> date, Function<T, @Nullable BigDecimal> value) {
        return compute(points, date, value, GrowthRate::monthsBetween, ReturnMetrics::annualizedReturnOverMonths);
    }

    private static <T> GrowthRate compute(List<T> points, Function<T, LocalDate> date, Function<T, @Nullable BigDecimal> value,
                                          ToLongBiFunction<LocalDate, LocalDate> span,
                                          BiFunction<BigDecimal, Long, @Nullable BigDecimal> annualize) {
        List<T> valid = points.stream()
                .filter(p -> value.apply(p) != null && value.apply(p).signum() > 0)
                .toList();
        if (valid.size() < 2) return NONE;
        T first = valid.getFirst();
        T last = valid.getLast();
        long gap = span.applyAsLong(date.apply(first), date.apply(last));
        if (gap <= 0) return NONE;
        BigDecimal lastIndex = ReturnMetrics.normalize(value.apply(last), value.apply(first)); // 첫 값 100 기준
        return new GrowthRate(scaled(annualize.apply(lastIndex, gap)), scaled(ReturnMetrics.cumulativeReturn(lastIndex)));
    }

    // 월 단위는 일자를 무시한다(같은 달이면 0개월)
    private static long monthsBetween(LocalDate first, LocalDate last) {
        return (last.getYear() * 12L + last.getMonthValue()) - (first.getYear() * 12L + first.getMonthValue());
    }

    private static @Nullable BigDecimal scaled(@Nullable BigDecimal value) {
        return value == null ? null : value.setScale(SCALE, RoundingMode.HALF_UP);
    }
}
