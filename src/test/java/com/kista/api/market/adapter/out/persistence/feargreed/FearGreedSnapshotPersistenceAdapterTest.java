package com.kista.api.market.adapter.out.persistence.feargreed;

import com.kista.shared.support.DataJpaTestBase;
import com.kista.api.market.domain.model.FearGreedRating;
import com.kista.api.market.domain.model.FearGreedSnapshot;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@Import(FearGreedSnapshotPersistenceAdapter.class)
@Execution(ExecutionMode.SAME_THREAD) // @DataJpaTest + parallel execution — 트랜잭션 경합 방지
class FearGreedSnapshotPersistenceAdapterTest extends DataJpaTestBase {

    @Autowired FearGreedSnapshotPersistenceAdapter snapshotAdapter;

    @Test
    void save_thenFindBySourceSince_returnsSavedSnapshot() {
        Instant snapshotDate = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        FearGreedSnapshot snapshot = FearGreedSnapshot.of("CNN", snapshotDate, 42, FearGreedRating.FEAR);

        snapshotAdapter.save(snapshot);

        List<FearGreedSnapshot> found = snapshotAdapter.findBySourceSince("CNN", snapshotDate.minus(1, ChronoUnit.HOURS));

        assertThat(found).hasSize(1);
        assertThat(found.getFirst().source()).isEqualTo("CNN");
        assertThat(found.getFirst().value()).isEqualTo(42);
        assertThat(found.getFirst().rating()).isEqualTo(FearGreedRating.FEAR);
        assertThat(found.getFirst().id()).isNotNull();
    }

    @Test
    void findBySourceSince_multipleSnapshots_returnsAscendingWithLatestLast() {
        Instant base = Instant.now().truncatedTo(ChronoUnit.MILLIS).minus(3, ChronoUnit.HOURS);

        snapshotAdapter.save(FearGreedSnapshot.of("OTHER", base, 10, FearGreedRating.EXTREME_FEAR));
        snapshotAdapter.save(FearGreedSnapshot.of("OTHER", base.plus(1, ChronoUnit.HOURS), 50, FearGreedRating.NEUTRAL));
        snapshotAdapter.save(FearGreedSnapshot.of("OTHER", base.plus(2, ChronoUnit.HOURS), 90, FearGreedRating.EXTREME_GREED));

        List<FearGreedSnapshot> found = snapshotAdapter.findBySourceSince("OTHER", base);

        assertThat(found).hasSize(3);
        assertThat(found).extracting(FearGreedSnapshot::value).containsExactly(10, 50, 90); // 시각 오름차순
        FearGreedSnapshot latest = found.getLast();
        assertThat(latest.value()).isEqualTo(90);
        assertThat(latest.rating()).isEqualTo(FearGreedRating.EXTREME_GREED);
    }

    @Test
    void findBySourceSince_separatesBySource() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);

        snapshotAdapter.save(FearGreedSnapshot.of("OTHER", now, 20, FearGreedRating.FEAR));
        snapshotAdapter.save(FearGreedSnapshot.of("CNN", now, 80, FearGreedRating.GREED));

        List<FearGreedSnapshot> otherOnly = snapshotAdapter.findBySourceSince("OTHER", now.minus(1, ChronoUnit.HOURS));
        List<FearGreedSnapshot> cnnOnly = snapshotAdapter.findBySourceSince("CNN", now.minus(1, ChronoUnit.HOURS));

        assertThat(otherOnly).hasSize(1);
        assertThat(otherOnly.getFirst().source()).isEqualTo("OTHER");
        assertThat(otherOnly.getFirst().value()).isEqualTo(20);
        assertThat(cnnOnly).hasSize(1);
        assertThat(cnnOnly.getFirst().source()).isEqualTo("CNN");
        assertThat(cnnOnly.getFirst().value()).isEqualTo(80);
    }

    @Test
    void findBySourceSince_beforeSinceBoundary_excludesOlderSnapshot() {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        Instant older = now.minus(2, ChronoUnit.HOURS);

        snapshotAdapter.save(FearGreedSnapshot.of("CNN", older, 30, FearGreedRating.FEAR));
        snapshotAdapter.save(FearGreedSnapshot.of("CNN", now, 60, FearGreedRating.NEUTRAL));

        List<FearGreedSnapshot> found = snapshotAdapter.findBySourceSince("CNN", now.minus(1, ChronoUnit.HOURS));

        assertThat(found).hasSize(1);
        assertThat(found.getFirst().value()).isEqualTo(60);
    }

    @Test
    void findEarliestAndLatestSnapshotDate_returnBoundsPerSource() {
        Instant base = Instant.now().truncatedTo(ChronoUnit.MILLIS).minus(3, ChronoUnit.HOURS);
        snapshotAdapter.save(FearGreedSnapshot.of("BOUNDS", base.plus(1, ChronoUnit.HOURS), 50, FearGreedRating.NEUTRAL));
        snapshotAdapter.save(FearGreedSnapshot.of("BOUNDS", base, 10, FearGreedRating.EXTREME_FEAR));
        snapshotAdapter.save(FearGreedSnapshot.of("BOUNDS", base.plus(2, ChronoUnit.HOURS), 90, FearGreedRating.EXTREME_GREED));

        assertThat(snapshotAdapter.findEarliestSnapshotDate("BOUNDS")).contains(base);
        assertThat(snapshotAdapter.findLatestSnapshotDate("BOUNDS")).contains(base.plus(2, ChronoUnit.HOURS));
        assertThat(snapshotAdapter.findLatestSnapshotDate("NONE")).isEmpty();
    }
}
