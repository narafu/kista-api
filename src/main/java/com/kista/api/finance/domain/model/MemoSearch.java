package com.kista.api.finance.domain.model;

import org.jspecify.annotations.Nullable;

import java.util.Locale;
import java.util.regex.Pattern;

// 메모 부분 일치 검색어 — 거래 목록·내보내기(SQL strpos(lower(memo), lower(:memo)))와 자산 내보내기(메모리)가 같은 규칙을 쓴다.
// 앞뒤 공백은 ui 검색창(JS trim())처럼 NBSP·BOM까지 자르고, 남는 게 없으면 검색 없음. 대소문자 무시, 메모 없는 행은 불일치.
public record MemoSearch(String text) {

    private static final Pattern EDGE_BLANK = Pattern.compile("^[\\s\\p{Zs}\\uFEFF]+|[\\s\\p{Zs}\\uFEFF]+$"); // 앞뒤 공백(NBSP·BOM 포함)

    // 빈 값(null·공백뿐)이면 null — 필터 없음
    public static @Nullable MemoSearch of(@Nullable String raw) {
        String text = raw == null ? "" : EDGE_BLANK.matcher(raw).replaceAll("");
        return text.isEmpty() ? null : new MemoSearch(text);
    }

    public boolean matches(@Nullable String memo) {
        return memo != null && memo.toLowerCase(Locale.ROOT).contains(text.toLowerCase(Locale.ROOT));
    }
}
