package com.kista.shared.platform.time;

import lombok.Getter;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;

import java.time.LocalDate;

// 목록 기간 프리셋(`range` 파라미터) — 서버가 KST 오늘 기준으로 시작일을 계산한다. 코드·라벨은 메타 번들이 준다
@Getter
@RequiredArgsConstructor
public enum DateRangePreset {
    LAST_7_DAYS("최근 7일", 7),
    LAST_30_DAYS("최근 30일", 30),
    LAST_90_DAYS("최근 90일", 90),
    LAST_180_DAYS("최근 180일", 180),
    YEAR_TO_DATE("올해", 0),
    ALL("전체", 0);

    private final String label; // 한국어 표시 이름 (메타 번들)
    private final int days;     // 오늘에서 거슬러 올라갈 일수 (LAST_* 전용)

    // 시작일(포함). 끝은 오늘까지(열림). ALL은 하한이 없어 null
    public @Nullable LocalDate startDate(LocalDate today) {
        return switch (this) {
            case YEAR_TO_DATE -> today.withDayOfYear(1);
            case ALL -> null;
            default -> today.minusDays(days - 1); // 오늘 포함 days일
        };
    }
}
