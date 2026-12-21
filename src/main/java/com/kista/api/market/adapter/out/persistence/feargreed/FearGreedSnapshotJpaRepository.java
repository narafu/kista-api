package com.kista.api.market.adapter.out.persistence.feargreed;

import com.kista.api.market.domain.model.FearGreedSource;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface FearGreedSnapshotJpaRepository extends JpaRepository<FearGreedSnapshotEntity, UUID> {
    // source + snapshot_date >= since, 시각 오름차순
    List<FearGreedSnapshotEntity> findBySourceAndSnapshotDateGreaterThanEqualOrderBySnapshotDateAsc(
            FearGreedSource source, Instant since);

    // source의 가장 이른 스냅샷 — 이력 시작 시각
    Optional<FearGreedSnapshotEntity> findFirstBySourceOrderBySnapshotDateAsc(FearGreedSource source);

    // source의 가장 늦은 스냅샷 — 새 값 여부 판정
    Optional<FearGreedSnapshotEntity> findFirstBySourceOrderBySnapshotDateDesc(FearGreedSource source);
}
