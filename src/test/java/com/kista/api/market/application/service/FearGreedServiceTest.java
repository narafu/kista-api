package com.kista.api.market.application.service;

import com.kista.api.market.adapter.out.feargreed.CnnFearGreedAdapter;
import com.kista.api.market.adapter.out.persistence.feargreed.FearGreedSnapshotStore;
import com.kista.api.market.domain.model.CnnFearGreedData;
import com.kista.api.market.domain.model.FearGreedSource;
import com.kista.api.market.domain.model.FearGreedRating;
import com.kista.api.market.domain.model.FearGreedScore;
import com.kista.api.market.domain.model.FearGreedSnapshot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.MockitoAnnotations;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// FearGreedService 순수 Mockito 단위 테스트 — CNN 수집·저장, 재시도, 새 값 판정
@Execution(ExecutionMode.SAME_THREAD)
class FearGreedServiceTest {

    private static final Instant COLLECTED_AT = Instant.parse("2026-07-16T22:00:00Z"); // KST 07-17 07:00

    @Mock private CnnFearGreedAdapter cnnFearGreedAdapter;
    @Mock private FearGreedSnapshotStore fearGreedSnapshotStore;

    private FearGreedService fearGreedService;

    @BeforeEach
    void setUp() {
        MockitoAnnotations.openMocks(this);
        fearGreedService = new FearGreedService(cnnFearGreedAdapter, fearGreedSnapshotStore);
        fearGreedService.retryDelays = List.of(Duration.ZERO, Duration.ZERO);
        when(fearGreedSnapshotStore.findLatest(FearGreedSource.CNN)).thenReturn(Optional.empty());
    }

    private static FearGreedSnapshot snapshotAt(Instant at) {
        return FearGreedSnapshot.of(FearGreedSource.CNN, at, 40, FearGreedRating.FEAR);
    }

    private static CnnFearGreedData data(double score, Instant observedAt) {
        return new CnnFearGreedData(FearGreedScore.of(score), FearGreedRating.GREED, observedAt);
    }

    @Test
    @DisplayName("CNN fetch 성공 시 반올림한 점수로 CNN 스냅샷 저장")
    void fetchAndSave_cnnSucceeds_savesCnnSnapshot() {
        when(cnnFearGreedAdapter.fetch()).thenReturn(data(69.6, null));

        fearGreedService.fetchAndSave(COLLECTED_AT);

        ArgumentCaptor<FearGreedSnapshot> captor = ArgumentCaptor.forClass(FearGreedSnapshot.class);
        verify(fearGreedSnapshotStore, times(1)).save(captor.capture());
        FearGreedSnapshot saved = captor.getValue();
        assertThat(saved.source()).isEqualTo(FearGreedSource.CNN);
        assertThat(saved.snapshotDate()).isEqualTo(COLLECTED_AT);
        assertThat(saved.value()).isEqualTo(70);
        assertThat(saved.rating()).isEqualTo(FearGreedRating.GREED);
    }

    @Test
    @DisplayName("CNN이 계속 실패하면 3회 시도 뒤 예외를 올린다 — 스케쥴러 골격이 FAILED로 알린다")
    void fetchAndSave_cnnFailsEveryTime_throwsAfterRetries() {
        RuntimeException cnnFailure = new RuntimeException("cnn api down");
        when(cnnFearGreedAdapter.fetch()).thenThrow(cnnFailure);

        assertThatThrownBy(() -> fearGreedService.fetchAndSave(COLLECTED_AT)).isSameAs(cnnFailure);
        verify(cnnFearGreedAdapter, times(3)).fetch();
        verify(fearGreedSnapshotStore, never()).save(any());
    }

    @Test
    @DisplayName("일시 실패 뒤 재시도가 성공하면 저장한다")
    void fetchAndSave_transientFailure_retriesAndSaves() {
        when(cnnFearGreedAdapter.fetch()).thenThrow(new RuntimeException("timeout")).thenReturn(data(40, null));

        fearGreedService.fetchAndSave(COLLECTED_AT);

        verify(cnnFearGreedAdapter, times(2)).fetch();
        verify(fearGreedSnapshotStore, times(1)).save(any());
    }

    @Test
    @DisplayName("CNN 기준 시각이 직전 저장보다 늦지 않으면 같은 값이라 저장하지 않는다")
    void fetchAndSave_notNewerThanLatest_skipsSave() {
        Instant latest = COLLECTED_AT.minus(Duration.ofHours(5));
        when(fearGreedSnapshotStore.findLatest(FearGreedSource.CNN)).thenReturn(Optional.of(snapshotAt(latest)));
        when(cnnFearGreedAdapter.fetch()).thenReturn(data(40, latest.minus(Duration.ofHours(1))));

        fearGreedService.fetchAndSave(COLLECTED_AT);

        verify(fearGreedSnapshotStore, never()).save(any());
    }

    @Test
    @DisplayName("CNN 기준 시각이 직전 저장보다 늦으면 저장한다")
    void fetchAndSave_newerThanLatest_saves() {
        Instant latest = COLLECTED_AT.minus(Duration.ofDays(1));
        when(fearGreedSnapshotStore.findLatest(FearGreedSource.CNN)).thenReturn(Optional.of(snapshotAt(latest)));
        when(cnnFearGreedAdapter.fetch()).thenReturn(data(40, COLLECTED_AT.minus(Duration.ofHours(1))));

        fearGreedService.fetchAndSave(COLLECTED_AT);

        verify(fearGreedSnapshotStore, times(1)).save(any());
    }

    @Test
    @DisplayName("기준 시각이 없으면 예전처럼 저장한다")
    void fetchAndSave_noObservedAt_saves() {
        when(fearGreedSnapshotStore.findLatest(FearGreedSource.CNN)).thenReturn(Optional.of(snapshotAt(COLLECTED_AT.minus(Duration.ofHours(5)))));
        when(cnnFearGreedAdapter.fetch()).thenReturn(data(40, null));

        fearGreedService.fetchAndSave(COLLECTED_AT);

        verify(fearGreedSnapshotStore, times(1)).save(any());
    }

    @Test
    @DisplayName("새 값 없이 5일이 넘으면 CNN 갱신 중단으로 보고 실패시킨다")
    void fetchAndSave_staleBeyondThreshold_throws() {
        Instant latest = COLLECTED_AT.minus(Duration.ofDays(6));
        when(fearGreedSnapshotStore.findLatest(FearGreedSource.CNN)).thenReturn(Optional.of(snapshotAt(latest)));
        when(cnnFearGreedAdapter.fetch()).thenReturn(data(40, latest.minus(Duration.ofHours(1))));

        assertThatThrownBy(() -> fearGreedService.fetchAndSave(COLLECTED_AT))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("갱신되지 않았습니다");
        verify(fearGreedSnapshotStore, never()).save(any());
    }
}
