package com.kista.shared.platform.time;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class DateRangePresetTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 5);

    @Test
    void LAST_N_DAYS는_오늘_포함_N일_전이다() {
        assertThat(DateRangePreset.LAST_7_DAYS.startDate(TODAY)).isEqualTo(TODAY.minusDays(6));
        assertThat(DateRangePreset.LAST_180_DAYS.startDate(TODAY)).isEqualTo(TODAY.minusDays(179));
    }

    @Test
    void 개월_프리셋은_월_단위로_거슬러_올라간다() {
        assertThat(DateRangePreset.LAST_3_MONTHS.startDate(TODAY)).isEqualTo(LocalDate.of(2026, 9, 6));
        assertThat(DateRangePreset.LAST_3_MONTHS.startDate(LocalDate.of(2026, 3, 31))).isEqualTo(LocalDate.of(2026, 1, 1));
    }

    @Test
    void 연_프리셋은_윤년_경계를_처리한다() {
        assertThat(DateRangePreset.LAST_1_YEAR.startDate(LocalDate.of(2024, 2, 29))).isEqualTo(LocalDate.of(2023, 3, 1));
        assertThat(DateRangePreset.LAST_5_YEARS.startDate(TODAY)).isEqualTo(LocalDate.of(2021, 12, 6));
    }

    @Test
    void YEAR_TO_DATE는_1월_1일_ALL은_null이다() {
        assertThat(DateRangePreset.YEAR_TO_DATE.startDate(TODAY)).isEqualTo(LocalDate.of(2026, 1, 1));
        assertThat(DateRangePreset.ALL.startDate(TODAY)).isNull();
    }
}
