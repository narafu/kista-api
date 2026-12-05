package com.kista.shared.platform.web;

import com.kista.shared.platform.time.DateRangePreset;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;
import org.springframework.format.annotation.DateTimeFormat;

import java.time.LocalDate;

// 목록 기간 쿼리(range 프리셋 또는 from·to 직접 입력) — 컨트롤러가 @ParameterObject로 받아 resolve한다
public record DateRangeQuery(
        @Schema(description = "기간 프리셋 코드(메타 dateRangePresets). from·to와 함께 쓰면 400") @Nullable DateRangePreset range,
        @Schema(description = "시작일(KST, 포함). range와 함께 쓰면 400") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) @Nullable LocalDate from,
        @Schema(description = "종료일(KST, 포함). range와 함께 쓰면 400") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) @Nullable LocalDate to) {

    // 해석된 날짜 구간 — null이면 그쪽 경계는 엔드포인트 기본값
    public record Bounds(@Nullable LocalDate from, @Nullable LocalDate to) {}

    public Bounds resolve(LocalDate today) {
        // 프리셋과 직접 입력 혼용 금지
        if (range != null && (from != null || to != null)) {
            throw new IllegalArgumentException("range와 from·to는 함께 지정할 수 없습니다.");
        }
        // 프리셋은 시작일만 정하고 종료는 엔드포인트 기본값
        if (range != null) {
            return new Bounds(range.startDate(today), null);
        }
        return new Bounds(from, to);
    }
}
