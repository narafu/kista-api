package com.kista.tradingcore.privacy.domain.model;

import org.jspecify.annotations.Nullable;

import java.time.LocalDate;
import java.util.UUID;

// 관리자 기준 매매표 keyset 조회 조건 — 정렬은 release_date DESC, id DESC. 필터는 null이면 미적용
public record PrivacyBasePageQuery(
        @Nullable LocalDate from,            // 발행일 하한(포함)
        @Nullable LocalDate to,              // 발행일 상한(포함)
        boolean sinceYearlyReset,            // 종목별 최근 연초 재설정일 이후만 (재설정 행이 없는 종목은 전체)
        @Nullable LocalDate cursorReleaseDate, // 커서 행의 release_date (첫 페이지는 null)
        @Nullable UUID cursorId,             // 커서 행의 id (첫 페이지는 null)
        @Nullable Integer limit              // null이면 전량
) {
    // 커서 값은 둘 다 있거나 둘 다 없어야 한다 — 반쪽 커서는 null 바인딩으로 SQL 오류가 난다
    public PrivacyBasePageQuery {
        if ((cursorReleaseDate == null) != (cursorId == null)) {
            throw new IllegalArgumentException("커서 값이 올바르지 않습니다.");
        }
    }
}
