package com.kista.shared.platform.time;

import org.jspecify.annotations.Nullable;

import java.time.Instant;
import java.time.LocalDate;

// KST 날짜 구간(양끝 포함)을 created_at 비교용 Instant 반열린 구간으로 바꾼다 — null이면 그쪽 경계 없음
public record KstDateRange(
        @Nullable Instant from,        // 하한(포함) — from@00:00 KST
        @Nullable Instant toExclusive  // 상한(미포함) — (to+1)@00:00 KST
) {

    public static KstDateRange of(@Nullable LocalDate from, @Nullable LocalDate to) {
        // 시작일이 종료일보다 늦으면 빈 결과 대신 400
        if (from != null && to != null && from.isAfter(to)) {
            throw new IllegalArgumentException("시작일이 종료일보다 늦을 수 없습니다.");
        }
        return new KstDateRange(
                from == null ? null : from.atStartOfDay(TimeZones.KST).toInstant(),
                to == null ? null : to.plusDays(1).atStartOfDay(TimeZones.KST).toInstant());
    }
}
