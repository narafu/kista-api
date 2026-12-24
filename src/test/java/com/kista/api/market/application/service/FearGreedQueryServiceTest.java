package com.kista.api.market.application.service;

import com.kista.api.market.adapter.out.feargreed.CryptoFearGreedAdapter;
import com.kista.api.market.adapter.out.persistence.feargreed.FearGreedSnapshotStore;
import com.kista.api.market.domain.model.FearGreedRating;
import com.kista.api.market.domain.model.FearGreedSnapshot;
import com.kista.api.market.domain.model.FearGreedSource;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT) // clock.instant() stub은 CNN 경로 일부 테스트에서 쓰이지 않는다
class FearGreedQueryServiceTest {

    private static final Instant NOW = Instant.parse("2026-10-20T03:00:00Z"); // KST 2026-10-20 12:00

    @Mock FearGreedSnapshotStore store;
    @Mock CryptoFearGreedAdapter cryptoAdapter;
    @Mock Clock clock;
    FearGreedQueryService service;

    @BeforeEach
    void setUp() {
        when(clock.instant()).thenReturn(NOW);
        service = new FearGreedQueryService(store, cryptoAdapter, clock);
    }

    private static FearGreedSnapshot crypto(String utcMidnight, int value) {
        return FearGreedSnapshot.of(FearGreedSource.CRYPTO, Instant.parse(utcMidnight), value, FearGreedRating.NEUTRAL);
    }

    private static List<FearGreedSnapshot> history(FearGreedSnapshot... snapshots) {
        return List.of(snapshots);
    }

    @Test
    void getRecent_passes_source_and_since_cutoff() {
        var snap = new FearGreedSnapshot(null, FearGreedSource.CNN, Instant.parse("2026-06-22T00:00:00Z"), 72, FearGreedRating.GREED, null);
        when(store.findBySourceSince(eq(FearGreedSource.CNN), any(Instant.class)))
                .thenReturn(List.of(snap));

        List<FearGreedSnapshot> result = service.getRecent(FearGreedSource.CNN, 90);

        assertThat(result).containsExactly(snap);
        ArgumentCaptor<Instant> since = ArgumentCaptor.forClass(Instant.class);
        verify(store).findBySourceSince(eq(FearGreedSource.CNN), since.capture());
        // 90일 전 KST 자정으로 조회해야 함
        Instant expected = LocalDate.of(2026, 10, 20).minusDays(90)
                .atStartOfDay(ZoneId.of("Asia/Seoul"))
                .toInstant();
        assertThat(since.getValue()).isEqualTo(expected);
        verifyNoInteractions(cryptoAdapter);
    }

    @Test
    void getRecent_returns_latest_snapshot_per_kst_day() {
        var day1Morning = new FearGreedSnapshot(null, FearGreedSource.CNN, Instant.parse("2026-06-21T00:00:00Z"), 40, FearGreedRating.FEAR, null);
        var day1Evening = new FearGreedSnapshot(null, FearGreedSource.CNN, Instant.parse("2026-06-21T09:00:00Z"), 55, FearGreedRating.NEUTRAL, null);
        var day2Morning = new FearGreedSnapshot(null, FearGreedSource.CNN, Instant.parse("2026-06-22T00:00:00Z"), 60, FearGreedRating.GREED, null);
        var day2Evening = new FearGreedSnapshot(null, FearGreedSource.CNN, Instant.parse("2026-06-22T09:00:00Z"), 72, FearGreedRating.GREED, null);
        when(store.findBySourceSince(eq(FearGreedSource.CNN), any(Instant.class)))
                .thenReturn(List.of(day1Morning, day1Evening, day2Morning, day2Evening));

        List<FearGreedSnapshot> result = service.getRecent(FearGreedSource.CNN, 90);

        assertThat(result).containsExactly(day1Evening, day2Evening);
    }

    @Test
    void getRecent_rejects_days_out_of_range() {
        assertThatThrownBy(() -> service.getRecent(FearGreedSource.CNN, -1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.getRecent(FearGreedSource.CRYPTO, 366)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(store, cryptoAdapter);
    }

    @Test
    void crypto_reads_history_from_api_not_db_and_cuts_by_kst_since() {
        // since = 2026-10-18 KST 00:00 = 2026-10-17T15:00Z → 10-17 UTC 자정 항목은 제외
        var oct17 = crypto("2026-10-17T00:00:00Z", 30);
        var oct18 = crypto("2026-10-18T00:00:00Z", 40);
        var oct19 = crypto("2026-10-19T00:00:00Z", 50);
        var oct20 = crypto("2026-10-20T00:00:00Z", 60);
        when(cryptoAdapter.fetchHistory(0)).thenReturn(history(oct17, oct18, oct19, oct20));

        List<FearGreedSnapshot> result = service.getRecent(FearGreedSource.CRYPTO, 2);

        assertThat(result).containsExactly(oct18, oct19, oct20);
        verifyNoInteractions(store);
    }

    @Test
    void crypto_history_is_cached_across_days_options() {
        when(cryptoAdapter.fetchHistory(anyInt())).thenReturn(history(crypto("2026-10-20T00:00:00Z", 60)));

        service.getRecent(FearGreedSource.CRYPTO, 30);
        service.getRecent(FearGreedSource.CRYPTO, 365);

        verify(cryptoAdapter, times(1)).fetchHistory(anyInt());
    }

    @Test
    void crypto_failure_returns_empty_and_is_cached_briefly() {
        var oct20 = crypto("2026-10-20T00:00:00Z", 60);
        when(cryptoAdapter.fetchHistory(anyInt()))
                .thenThrow(new IllegalStateException("alternative.me down"))
                .thenReturn(history(oct20));

        // 실패 → 빈 결과, 실패 TTL 안에서는 외부 재호출 없음
        assertThat(service.getRecent(FearGreedSource.CRYPTO, 30)).isEmpty();
        assertThat(service.getRecent(FearGreedSource.CRYPTO, 30)).isEmpty();
        verify(cryptoAdapter, times(1)).fetchHistory(anyInt());

        // 실패 TTL 경과 후 재조회
        when(clock.instant()).thenReturn(NOW.plus(FearGreedQueryService.CRYPTO_FAILURE_TTL));
        assertThat(service.getRecent(FearGreedSource.CRYPTO, 30)).containsExactly(oct20);
        verify(cryptoAdapter, times(2)).fetchHistory(anyInt());
    }

    @Test
    void crypto_cache_expires_after_one_hour() {
        when(cryptoAdapter.fetchHistory(anyInt())).thenReturn(history(crypto("2026-10-20T00:00:00Z", 60)));

        service.getRecent(FearGreedSource.CRYPTO, 30);
        when(clock.instant()).thenReturn(NOW.plus(Duration.ofMinutes(59)));
        service.getRecent(FearGreedSource.CRYPTO, 30);
        verify(cryptoAdapter, times(1)).fetchHistory(anyInt());

        when(clock.instant()).thenReturn(NOW.plus(Duration.ofMinutes(61)));
        service.getRecent(FearGreedSource.CRYPTO, 30);
        verify(cryptoAdapter, times(2)).fetchHistory(anyInt());
    }

    @Test
    void cnn_is_unaffected_by_crypto_failure() {
        var snap = new FearGreedSnapshot(null, FearGreedSource.CNN, Instant.parse("2026-10-20T00:00:00Z"), 72, FearGreedRating.GREED, null);
        when(store.findBySourceSince(eq(FearGreedSource.CNN), any(Instant.class))).thenReturn(List.of(snap));
        when(cryptoAdapter.fetchHistory(anyInt())).thenThrow(new IllegalStateException("alternative.me down"));

        // CRYPTO는 빈 이력(null이 아님), CNN은 그대로
        assertThat(service.getRecent(FearGreedSource.CRYPTO, 30)).isEmpty();
        assertThat(service.getRecent(FearGreedSource.CNN, 30)).containsExactly(snap);
    }

    @Test
    void days_zero_collapses_to_last_per_kst_iso_week_with_boundary() {
        // KST 월요일 00:00 직전(일요일 23:59)은 앞 주, 직후(월 00:00)는 새 주
        var sunLate = FearGreedSnapshot.of(FearGreedSource.CNN, Instant.parse("2026-10-18T14:59:00Z"), 40, FearGreedRating.FEAR); // KST 10-18(일) 23:59
        var monStart = FearGreedSnapshot.of(FearGreedSource.CNN, Instant.parse("2026-10-18T15:00:00Z"), 50, FearGreedRating.NEUTRAL); // KST 10-19(월) 00:00
        var wedB = FearGreedSnapshot.of(FearGreedSource.CNN, Instant.parse("2026-10-21T03:00:00Z"), 60, FearGreedRating.GREED);
        when(store.findBySourceSince(eq(FearGreedSource.CNN), any(Instant.class))).thenReturn(List.of(sunLate, monStart, wedB));

        List<FearGreedSnapshot> result = service.getRecent(FearGreedSource.CNN, 0);

        assertThat(result).containsExactly(sunLate, wedB); // 앞 주 마지막=일요일 23:59, 이번 주(진행 중) 마지막=wedB(=실제 최신값)
        var since = ArgumentCaptor.forClass(Instant.class);
        verify(store).findBySourceSince(eq(FearGreedSource.CNN), since.capture());
        assertThat(since.getValue()).isEqualTo(Instant.EPOCH);
    }

    @Test
    void days_zero_crypto_utc_midnight_keeps_kst_date_and_uses_single_external_call() {
        // UTC 00:00 = KST 09:00 같은 날 — 일요일(10-18) UTC 자정은 KST 일요일이라 앞 주, 월요일(10-19)은 새 주
        var sun = crypto("2026-10-18T00:00:00Z", 30);
        var mon = crypto("2026-10-19T00:00:00Z", 40);
        var tue = crypto("2026-10-20T00:00:00Z", 50);
        when(cryptoAdapter.fetchHistory(0)).thenReturn(history(sun, mon, tue));

        assertThat(service.getRecent(FearGreedSource.CRYPTO, 0)).containsExactly(sun, tue);
        service.getRecent(FearGreedSource.CRYPTO, 365);
        verify(cryptoAdapter, times(1)).fetchHistory(anyInt());
    }

    @Test
    void days_zero_crypto_failure_keeps_cnn() {
        var snap = FearGreedSnapshot.of(FearGreedSource.CNN, Instant.parse("2026-10-20T00:00:00Z"), 72, FearGreedRating.GREED);
        when(store.findBySourceSince(eq(FearGreedSource.CNN), any(Instant.class))).thenReturn(List.of(snap));
        when(cryptoAdapter.fetchHistory(anyInt())).thenThrow(new IllegalStateException("down"));

        assertThat(service.getRecent(FearGreedSource.CRYPTO, 0)).isEmpty();
        assertThat(service.getRecent(FearGreedSource.CNN, 0)).containsExactly(snap);
    }

    @Test
    void getRecent_rejects_negative_and_over_max_days() {
        assertThatThrownBy(() -> service.getRecent(FearGreedSource.CNN, -1)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> service.getRecent(FearGreedSource.CRYPTO, 366)).isInstanceOf(IllegalArgumentException.class);
    }
}
