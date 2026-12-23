package com.kista.api.finance.domain.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("MemoSearch 메모 검색어 규칙")
class MemoSearchTest {

    @Test
    @DisplayName("앞뒤 공백은 NBSP·BOM까지 자르고, 남는 게 없으면 필터 없음(null)")
    void of_trimsLikeJsTrim() {
        assertThat(MemoSearch.of("\u00A0 점심\uFEFF ")).isEqualTo(new MemoSearch("점심"));
        assertThat(MemoSearch.of(" \u00A0\uFEFF")).isNull();
        assertThat(MemoSearch.of(null)).isNull();
    }

    @Test
    @DisplayName("대소문자 무시 부분 일치, 메모 없는 행은 불일치")
    void matches_caseInsensitivePartial() {
        MemoSearch search = MemoSearch.of("REBAL");
        assertThat(search.matches("ISA 계좌 Rebalance")).isTrue();
        assertThat(search.matches("연금")).isFalse();
        assertThat(search.matches(null)).isFalse();
    }
}
