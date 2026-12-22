package com.kista.api.market.application.port.output;

import com.kista.api.market.domain.model.FearGreedSource;
import com.kista.api.market.domain.model.FearGreedSnapshot;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface FearGreedSnapshotPort {
    void save(FearGreedSnapshot snapshot);
    // source 기준 since(포함) 이후 스냅샷을 시각 오름차순으로 조회
    List<FearGreedSnapshot> findBySourceSince(FearGreedSource source, Instant since);
    // source의 가장 이른 스냅샷 시각 — 없으면 empty
    Optional<Instant> findEarliestSnapshotDate(FearGreedSource source);
    // source의 가장 늦은 스냅샷 시각 — 없으면 empty
    Optional<Instant> findLatestSnapshotDate(FearGreedSource source);
}
