package com.kista.shared.platform.time;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

class DailyBarSettlementTest {

    @Test
    void 뉴욕_16시16분_전이면_어제가_마지막_확정일이다() {
        // 2026-12-18 16:15 뉴욕(EST) = 21:15Z
        assertThat(DailyBarSettlement.lastSettledDate(Instant.parse("2026-12-18T21:15:00Z"))).isEqualTo(LocalDate.of(2026, 12, 17));
    }

    @Test
    void 뉴욕_16시16분부터는_오늘이_마지막_확정일이다() {
        // 16:16 뉴욕 = 21:16Z, KST로는 다음 날 06:16 — KST 오전에 백테스트해도 전날 미국장 봉을 쓴다
        assertThat(DailyBarSettlement.lastSettledDate(Instant.parse("2026-12-18T21:16:00Z"))).isEqualTo(LocalDate.of(2026, 12, 18));
        assertThat(DailyBarSettlement.lastSettledDate(Instant.parse("2026-12-19T04:00:00Z"))).isEqualTo(LocalDate.of(2026, 12, 18));
    }

    @Test
    void 서머타임에도_뉴욕_현지_시각으로_판정한다() {
        // 2026-07-10 16:16 뉴욕(EDT) = 20:16Z
        assertThat(DailyBarSettlement.isSettled(LocalDate.of(2026, 7, 10), Instant.parse("2026-07-10T20:15:59Z"))).isFalse();
        assertThat(DailyBarSettlement.isSettled(LocalDate.of(2026, 7, 10), Instant.parse("2026-07-10T20:16:00Z"))).isTrue();
    }

    @Test
    void 확정일_뒤_날짜는_마지막_확정일로_자르고_이전_날짜는_그대로_둔다() {
        Instant beforeSettle = Instant.parse("2026-12-18T21:15:00Z"); // 마지막 확정일 2026-12-17
        assertThat(DailyBarSettlement.clampToSettled(LocalDate.of(2026, 12, 18), beforeSettle)).isEqualTo(LocalDate.of(2026, 12, 17));
        assertThat(DailyBarSettlement.clampToSettled(LocalDate.of(2026, 12, 17), beforeSettle)).isEqualTo(LocalDate.of(2026, 12, 17));
        assertThat(DailyBarSettlement.clampToSettled(LocalDate.of(2026, 12, 1), beforeSettle)).isEqualTo(LocalDate.of(2026, 12, 1));
    }
}
