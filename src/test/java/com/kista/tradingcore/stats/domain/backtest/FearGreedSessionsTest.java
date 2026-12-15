package com.kista.tradingcore.stats.domain.backtest;

import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.stats.domain.model.FearGreedReading;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class FearGreedSessionsTest {

    private static final LocalDate THU = LocalDate.of(2025, 12, 4); // 미국 장 D
    private static final LocalDate FRI = LocalDate.of(2025, 12, 5); // 다음 장 N

    private static FearGreedReading kst(String dateTime, int value) {
        Instant at = LocalDateTime.parse(dateTime).atZone(TimeZones.KST).toInstant();
        return new FearGreedReading(at, BigDecimal.valueOf(value));
    }

    @Test
    @DisplayName("D 장 마감과 N 22:00 KST 사이 마지막 값을 D에 붙인다")
    void picksLatestReadingBeforeOpenBatch() {
        List<FearGreedReading> readings = List.of(
                kst("2025-12-05T05:00", 40),  // D 장 중(마감 전, 마감은 KST 06:00) — 제외
                kst("2025-12-05T07:00", 45),
                kst("2025-12-05T12:00", 47),  // 구간 안 마지막
                kst("2025-12-05T22:30", 60)); // 개장 배치 뒤 — 제외

        Map<LocalDate, BigDecimal> result = FearGreedSessions.bySession(readings, List.of(THU), List.of(FRI));

        assertThat(result.get(THU)).isEqualByComparingTo("47");
    }

    @Test
    @DisplayName("백필처럼 장 마감 시각 정각 값도 그 장의 값이다")
    void includesReadingExactlyAtClose() {
        List<FearGreedReading> readings = List.of(new FearGreedReading(FearGreedSessions.closeOf(THU), BigDecimal.valueOf(33)));

        assertThat(FearGreedSessions.bySession(readings, List.of(THU), List.of(FRI))).containsEntry(THU, BigDecimal.valueOf(33));
    }

    @Test
    @DisplayName("구간에 값이 없으면 직전 값으로 메우지 않고 키를 넣지 않는다")
    void leavesGapEmpty() {
        List<FearGreedReading> readings = List.of(kst("2025-12-04T12:00", 50)); // D 장 마감 전(전날 값)

        assertThat(FearGreedSessions.bySession(readings, List.of(THU), List.of(FRI))).isEmpty();
    }
}
