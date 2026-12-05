package com.kista.shared.platform.time;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

import java.time.LocalDate;
import java.time.Period;

// 목록 기간 프리셋(`range` 파라미터) — 서버가 KST 오늘 기준으로 시작일을 계산한다. 코드·라벨은 메타 번들이 준다
@Getter
@RequiredArgsConstructor
public enum DateRangePreset {
    LAST_7_DAYS("최근 7일", Period.ofDays(7)),
    LAST_30_DAYS("최근 30일", Period.ofDays(30)),
    LAST_90_DAYS("최근 90일", Period.ofDays(90)),
    LAST_180_DAYS("최근 180일", Period.ofDays(180)),
    LAST_3_MONTHS("최근 3개월", Period.ofMonths(3)),
    LAST_6_MONTHS("최근 6개월", Period.ofMonths(6)),
    LAST_1_YEAR("최근 1년", Period.ofYears(1)),
    LAST_5_YEARS("최근 5년", Period.ofYears(5)),
    YEAR_TO_DATE("올해", null),
    ALL("전체", null);

    private final String label;             // 한국어 표시 이름 (메타 번들)
    private final @Nullable Period period;  // 오늘에서 거슬러 올라갈 기간 (LAST_* 전용)

    // 시작일(포함). 끝은 오늘까지(열림). ALL은 하한이 없어 null
    public @Nullable LocalDate startDate(LocalDate today) {
        return switch (this) {
            case YEAR_TO_DATE -> today.withDayOfYear(1);
            case ALL -> null;
            default -> today.minus(period).plusDays(1); // 오늘 포함 기간
        };
    }
}
