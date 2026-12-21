package com.kista.api.market.adapter.out.persistence.feargreed;

import com.kista.api.market.domain.model.FearGreedSource;
import com.kista.api.market.domain.model.FearGreedSnapshot;
import com.kista.api.market.application.port.output.FearGreedSnapshotPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

@Component
@RequiredArgsConstructor
public class FearGreedSnapshotPersistenceAdapter implements FearGreedSnapshotPort {

    private final FearGreedSnapshotJpaRepository repository;

    @Override
    public void save(FearGreedSnapshot snapshot) {
        repository.save(FearGreedSnapshotEntity.from(snapshot));
    }

    @Override
    public List<FearGreedSnapshot> findBySourceSince(FearGreedSource source, Instant since) {
        return repository
                .findBySourceAndSnapshotDateGreaterThanEqualOrderBySnapshotDateAsc(source, since)
                .stream()
                .map(FearGreedSnapshotEntity::toDomain)
                .toList();
    }

    @Override
    public Optional<Instant> findEarliestSnapshotDate(FearGreedSource source) {
        return repository.findFirstBySourceOrderBySnapshotDateAsc(source).map(FearGreedSnapshotEntity::getSnapshotDate);
    }

    @Override
    public Optional<Instant> findLatestSnapshotDate(FearGreedSource source) {
        return repository.findFirstBySourceOrderBySnapshotDateDesc(source).map(FearGreedSnapshotEntity::getSnapshotDate);
    }
}
