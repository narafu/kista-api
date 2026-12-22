package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.platform.time.TimeZones;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static org.assertj.core.api.Assertions.assertThat;

// 시작 판정 규칙 자체는 VrCycleStartTest가 고정한다 — 여기서는 어떤 조정을 되돌리는지만 본다
class VrOpeningPoolTest {

    private static final LocalDate START = LocalDate.of(2026, 12, 14);
    private final StrategyCycle cycle = aStrategyCycle().startDate(START).build();
    private final UUID openingRowId = UUID.randomUUID();
    private final CyclePosition opening = aCyclePosition().id(openingRowId).strategyCycleId(cycle.id())
            .deposit(new BigDecimal("16000.00")).holdings(BigDecimal.ZERO).build();
    private final Instant startedFrom = START.atTime(12, 0).atZone(TimeZones.KST).toInstant();

    private CycleCapitalEvent event(CycleCapitalEvent.Kind kind, UUID rowId, String amount, LocalDateTime kst) {
        return new CycleCapitalEvent(UUID.randomUUID(), cycle.id(), rowId, kind,
                new BigDecimal(amount), BigDecimal.ZERO, new BigDecimal(amount), kst.atZone(TimeZones.KST).toInstant());
    }

    @Test
    void revertsOnlyOpeningRowAdjustmentsAfterStart() {
        List<CycleCapitalEvent> events = List.of(
                event(CycleCapitalEvent.Kind.INJECT, openingRowId, "5000.00", START.atTime(3, 0)),           // 시작 전 → 유지
                event(CycleCapitalEvent.Kind.INJECT, openingRowId, "1000.00", START.atTime(13, 0)),          // 시작 후 → 되돌림
                event(CycleCapitalEvent.Kind.RESET, openingRowId, "700.00", START.atTime(14, 0)),            // 재설정 → 유지
                event(CycleCapitalEvent.Kind.INJECT, UUID.randomUUID(), "300.00", START.atTime(15, 0)));     // 다른 행 → 대상 아님

        assertThat(VrOpeningPool.of(opening, events, at -> !at.isBefore(startedFrom))).isEqualByComparingTo("15000.00");
    }
}
