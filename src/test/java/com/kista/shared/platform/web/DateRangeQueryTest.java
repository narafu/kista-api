package com.kista.shared.platform.web;

import com.kista.shared.platform.time.DateRangePreset;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DateRangeQueryTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 5);
    private static final LocalDate FROM = LocalDate.of(2026, 1, 1);

    @Test
    void range만_주면_시작일만_채운다() {
        assertThat(new DateRangeQuery(DateRangePreset.LAST_7_DAYS, null, null).resolve(TODAY))
                .isEqualTo(new DateRangeQuery.Bounds(TODAY.minusDays(6), null));
    }

    @Test
    void from_to만_주면_그대로_돌려준다() {
        assertThat(new DateRangeQuery(null, FROM, TODAY).resolve(TODAY))
                .isEqualTo(new DateRangeQuery.Bounds(FROM, TODAY));
    }

    @Test
    void 아무것도_없으면_둘_다_null이다() {
        assertThat(new DateRangeQuery(null, null, null).resolve(TODAY))
                .isEqualTo(new DateRangeQuery.Bounds(null, null));
    }

    @Test
    void range와_from_또는_to를_함께_주면_예외다() {
        assertThatThrownBy(() -> new DateRangeQuery(DateRangePreset.ALL, FROM, null).resolve(TODAY))
                .isInstanceOf(IllegalArgumentException.class).hasMessage("range와 from·to는 함께 지정할 수 없습니다.");
        assertThatThrownBy(() -> new DateRangeQuery(DateRangePreset.ALL, null, TODAY).resolve(TODAY))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
