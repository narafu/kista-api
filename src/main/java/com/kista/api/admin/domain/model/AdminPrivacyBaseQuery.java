package com.kista.api.admin.domain.model;

import org.jspecify.annotations.Nullable;

import java.time.LocalDate;
import java.util.UUID;

// 관리자 PRIVACY 기준 매매표 조회 조건 — 정렬은 release_date DESC, id DESC. 필터는 null이면 미적용
public record AdminPrivacyBaseQuery(
        @Nullable LocalDate from,              // 발행일 하한(포함)
        @Nullable LocalDate to,                // 발행일 상한(포함)
        boolean sinceYearlyReset,              // 종목별 최근 연초 재설정일 이후만
        @Nullable LocalDate cursorReleaseDate, // 커서 행의 release_date (첫 페이지는 null)
        @Nullable UUID cursorId,               // 커서 행의 id (첫 페이지는 null)
        @Nullable Integer limit                // hasMore 판정용 size+1, null이면 전량
) {
}
