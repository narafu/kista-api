package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.platform.time.TimeZones;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;

import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static org.assertj.core.api.Assertions.assertThat;

class VrOpeningPoolTest {

    private static final LocalDate START = LocalDate.of(2026, 12, 14);
    private final StrategyCycle cycle = aStrategyCycle().startDate(START).build();
    private final UUID openingRowId = UUID.randomUUID();
    private final CyclePosition opening = aCyclePosition().id(openingRowId).strategyCycleId(cycle.id())
            .deposit(new BigDecimal("16000.00")).holdings(BigDecimal.ZERO).build();

    private CycleCapitalEvent inject(String amount, LocalDateTime kst) {
        return new CycleCapitalEvent(UUID.randomUUID(), cycle.id(), openingRowId, CycleCapitalEvent.Kind.INJECT,
                new BigDecimal(amount), BigDecimal.ZERO, new BigDecimal(amount), kst.atZone(TimeZones.KST).toInstant());
    }

    @Test
    void eventsOnOtherDaysThanStartAreClassifiedWithoutTradeDateLookup() {
        // 거래일은 조정 시각의 KST 날짜이거나 그다음 날이라, 시작일과 다른 날의 조정은 세션을 읽지 않고도 판정된다
        Function<Instant, LocalDate> noLookup = at -> {
            throw new AssertionError("시작일이 아닌 조정은 거래일을 조회하지 않는다: " + at);
        };
        List<CycleCapitalEvent> events = List.of(
                inject("5000.00", START.minusDays(1).atTime(23, 0)),  // 시작 전 → 유지
                inject("1000.00", START.plusDays(1).atTime(1, 0)));   // 시작 후 → 되돌림

        assertThat(VrOpeningPool.of(cycle, opening, events, noLookup)).isEqualByComparingTo("15000.00");
    }

    @Test
    void eventsOnStartDayUseTradeDateOfTheirTime() {
        // 시작일 당일 조정만 그 시각의 거래일로 본다 — 마감 경계 전이면 거래일 = 시작일(시작 전), 뒤면 다음 날(시작 후)
        List<Instant> lookedUp = new ArrayList<>();
        Function<Instant, LocalDate> tradeDateAt = at -> {
            lookedUp.add(at);
            return at.atZone(TimeZones.KST).getHour() < 5 ? START : START.plusDays(1);
        };
        List<CycleCapitalEvent> events = List.of(
                inject("5000.00", START.atTime(3, 0)),   // 거래일 = 시작일 → 시작 전 → 유지
                inject("1000.00", START.atTime(12, 0))); // 거래일 = 다음 날 → 시작 후 → 되돌림

        assertThat(VrOpeningPool.of(cycle, opening, events, tradeDateAt)).isEqualByComparingTo("15000.00");
        assertThat(lookedUp).hasSize(2);
    }
}
