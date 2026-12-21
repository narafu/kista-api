package com.kista.api.market.application.service;

import com.kista.api.market.domain.model.FearGreedSource;
import com.kista.api.market.application.port.output.CnnFearGreedPort;
import com.kista.api.market.application.port.output.CnnFearGreedPort.CnnFearGreedData;
import com.kista.api.market.application.port.output.FearGreedSnapshotPort;
import com.kista.api.market.domain.model.FearGreedRating;
import com.kista.api.market.domain.model.FearGreedScore;
import com.kista.api.market.domain.model.FearGreedSnapshot;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class FearGreedLatestServiceTest {

    // 2026-12-15(화) 14:30Z = KST 12-15 23:30 = 뉴욕 09:30 개장 — 직전 장 마감은 12-14(월) 16:00 뉴욕 = 21:00Z
    private static final Instant OPEN = Instant.parse("2026-12-15T14:30:00Z");
    private static final Instant MON_CLOSE = Instant.parse("2026-12-14T21:00:00Z");

    private final CnnFearGreedPort cnn = mock(CnnFearGreedPort.class);
    private final FearGreedSnapshotPort snapshots = mock(FearGreedSnapshotPort.class);
    private final MarketCalendarPort calendar = mock(MarketCalendarPort.class);
    private FearGreedLatestService service;

    @BeforeEach
    void setUp() {
        when(calendar.isUsSessionOpen(any(LocalDate.class)))
                .thenAnswer(i -> i.<LocalDate>getArgument(0).getDayOfWeek().getValue() <= DayOfWeek.FRIDAY.getValue());
        service = new FearGreedLatestService(cnn, snapshots, calendar, Clock.fixed(OPEN, ZoneOffset.UTC));
        service.retryDelay = Duration.ZERO;
    }

    private static CnnFearGreedData live(double score) {
        return new CnnFearGreedData(FearGreedScore.of(score), FearGreedRating.FEAR, null);
    }

    private static FearGreedSnapshot snapshot(Instant at, int value) {
        return FearGreedSnapshot.of(FearGreedSource.CNN, at, value, FearGreedRating.FEAR);
    }

    @Test
    void returns_live_score_with_two_decimals() {
        when(cnn.fetch()).thenReturn(live(23.456));

        assertThat(service.latest()).contains(new java.math.BigDecimal("23.46"));
        verify(snapshots, never()).findLatest(any());
    }

    @Test
    void retries_once_before_falling_back() {
        when(cnn.fetch()).thenThrow(new RuntimeException("timeout")).thenReturn(live(30));

        assertThat(service.latest()).contains(new java.math.BigDecimal("30.00"));
        verify(cnn, times(2)).fetch();
    }

    @Test
    void falls_back_to_snapshot_saved_after_last_us_close() {
        when(cnn.fetch()).thenThrow(new RuntimeException("down"));
        when(snapshots.findLatest(FearGreedSource.CNN)).thenReturn(Optional.of(snapshot(MON_CLOSE.plus(Duration.ofHours(1)), 21))); // KST 07:00 수집분

        assertThat(service.latest()).contains(new java.math.BigDecimal("21.00"));
        verify(cnn, times(2)).fetch();
    }

    @Test
    void does_not_use_snapshot_older_than_last_us_close() {
        when(cnn.fetch()).thenThrow(new RuntimeException("down"));
        when(snapshots.findLatest(FearGreedSource.CNN)).thenReturn(Optional.of(snapshot(MON_CLOSE.minus(Duration.ofMinutes(1)), 21)));

        assertThat(service.latest()).isEmpty();
    }

    @Test
    void out_of_range_live_score_is_rejected_and_falls_back() {
        when(cnn.fetch()).thenThrow(new IllegalArgumentException("공포탐욕지수(150)는 0~100이어야 합니다."));
        when(snapshots.findLatest(FearGreedSource.CNN)).thenReturn(Optional.empty());

        assertThat(service.latest()).isEmpty();
    }

    @Test
    void weekend_uses_friday_close() {
        // 일요일 → 직전 장 마감은 금요일 12-11 16:00 뉴욕 = 21:00Z
        service = new FearGreedLatestService(cnn, snapshots, calendar, Clock.fixed(Instant.parse("2026-12-13T12:00:00Z"), ZoneOffset.UTC));
        service.retryDelay = Duration.ZERO;
        when(cnn.fetch()).thenThrow(new RuntimeException("down"));
        when(snapshots.findLatest(FearGreedSource.CNN)).thenReturn(Optional.of(snapshot(Instant.parse("2026-12-11T22:00:00Z"), 44)));

        assertThat(service.latest()).contains(new java.math.BigDecimal("44.00"));
    }

    @Test
    void afterLastClose_reads_snapshot_only_without_calling_cnn() {
        when(snapshots.findLatest(FearGreedSource.CNN)).thenReturn(Optional.of(snapshot(MON_CLOSE.plus(Duration.ofHours(10)), 33)));

        assertThat(service.afterLastClose()).contains(new java.math.BigDecimal("33.00"));
        verify(cnn, never()).fetch();
    }
}
