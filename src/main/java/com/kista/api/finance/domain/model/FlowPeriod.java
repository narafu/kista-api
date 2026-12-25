package com.kista.api.finance.domain.model;

import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;

// 수입·소비·저축 집계 기간 — 월간은 그 달 전체, 연간은 올해도 그 해 1/1~12/31 전체.
// 연간 모드의 month는 연도만 의미한다(월은 무시).
public record FlowPeriod(YearMonth month, Mode mode) {

    public enum Mode {MONTHLY, YEARLY}

    public record DateRange(LocalDate from, LocalDate to) {
        public boolean contains(LocalDate date) {
            return !date.isBefore(from) && !date.isAfter(to);
        }
    }

    // 추이 버킷 하나 — label은 월간 "yyyy-MM", 연간 "yyyy"
    public record Bucket(String label, DateRange range) {}

    public DateRange range() {
        if (mode == Mode.MONTHLY) {
            return new DateRange(month.atDay(1), month.atEndOfMonth());
        }
        int year = month.getYear();
        return new DateRange(LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31));
    }

    // 기준일까지로 자른 범위 — 연간이고 기준일의 해일 때만 기준일에서 끝나고, 그 밖에는 range()와 같다.
    // 전년 비교의 올해 쪽 합은 오늘을, 연 평균은 이번 달(월간이면 선택월) 말일을 기준일로 넘긴다
    public DateRange rangeUntil(LocalDate refDate) {
        DateRange full = range();
        return mode == Mode.YEARLY && month.getYear() == refDate.getYear() ? new DateRange(full.from(), refDate) : full;
    }

    // 전년 비교 범위 — 올해는 전년 1/1~전년 같은 월일(없는 날짜면 그 달 말일), 과거 연도는 전년 전체
    public DateRange previousYearRange(LocalDate today) {
        int year = month.getYear();
        int prevYear = year - 1;
        LocalDate from = LocalDate.of(prevYear, 1, 1);
        if (year != today.getYear()) {
            return new DateRange(from, LocalDate.of(prevYear, 12, 31));
        }
        YearMonth prevMonth = YearMonth.of(prevYear, today.getMonth());
        // 윤년 2/29 등 전년에 없는 일자는 말일로 맞춘다
        int day = Math.min(today.getDayOfMonth(), prevMonth.lengthOfMonth());
        return new DateRange(from, prevMonth.atDay(day));
    }

    // 연 평균 분모 — 올해(기준일의 해)면 기준일의 월, 아니면 12
    public int elapsedMonthsInYear(LocalDate today) {
        return month.getYear() == today.getYear() ? today.getMonthValue() : 12;
    }

    // 최근 limit개 버킷(오래된 순) — 월간은 선택월에서 limit-1개월 전까지, 연간은 선택 연도에서 limit-1년 전까지
    public List<Bucket> buckets(int limit) {
        List<Bucket> buckets = new ArrayList<>();
        for (int i = limit - 1; i >= 0; i--) {
            if (mode == Mode.MONTHLY) {
                YearMonth m = month.minusMonths(i);
                buckets.add(new Bucket(m.toString(), new FlowPeriod(m, Mode.MONTHLY).range()));
            } else {
                int year = month.getYear() - i;
                // 버킷 끝은 range()와 같은 규칙이라 요약 합계와 추이 마지막 점이 같은 값을 낸다
                DateRange range = new FlowPeriod(YearMonth.of(year, 1), Mode.YEARLY).range();
                buckets.add(new Bucket(String.valueOf(year), range));
            }
        }
        return buckets;
    }

    // 가장 오래된 거래일이 속한 월/연도부터 선택 월/연도까지의 버킷 수(최소 1)
    public int bucketCountSince(LocalDate earliest) {
        // 입력 날짜가 극단값이어도 넘치지 않게 long으로 세고 MAX_ALL_BUCKETS로 자른다
        long years = (long) month.getYear() - earliest.getYear();
        long span = mode == Mode.YEARLY ? years + 1 : years * 12 + (month.getMonthValue() - earliest.getMonthValue()) + 1;
        return (int) Math.clamp(span, 1, MAX_ALL_BUCKETS);
    }

    // 전체 조회의 버킷 상한(월간 100년) — 거래 날짜·month 파라미터로 버킷 수를 무한정 키우지 못하게 한다
    public static final int MAX_ALL_BUCKETS = 1200;
}
