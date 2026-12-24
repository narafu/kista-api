package com.kista.api.market.adapter.out.persistence.feargreed;

import com.kista.api.market.domain.model.FearGreedSource;
import com.kista.api.market.domain.model.FearGreedSnapshot;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Component
@RequiredArgsConstructor
public class FearGreedSnapshotStore {

    private final FearGreedSnapshotJpaRepository repository;

    public void save(FearGreedSnapshot snapshot) {
        repository.save(FearGreedSnapshotEntity.from(snapshot));
    }

    // source 기준 since(포함) 이후 스냅샷을 시각 오름차순으로 조회
    public List<FearGreedSnapshot> findBySourceSince(FearGreedSource source, Instant since) {
        return repository
                .findBySourceAndSnapshotDateGreaterThanEqualOrderBySnapshotDateAsc(source, since)
                .stream()
                .map(FearGreedSnapshotEntity::toDomain)
                .toList();
    }

    // source의 가장 이른 스냅샷 시각 — 없으면 empty
    public Optional<Instant> findEarliestSnapshotDate(FearGreedSource source) {
        return repository.findFirstBySourceOrderBySnapshotDateAsc(source).map(FearGreedSnapshotEntity::getSnapshotDate);
    }

    // source의 가장 늦은 스냅샷 — 없으면 empty
    public Optional<FearGreedSnapshot> findLatest(FearGreedSource source) {
        return repository.findFirstBySourceOrderBySnapshotDateDesc(source).map(FearGreedSnapshotEntity::toDomain);
    }
}
