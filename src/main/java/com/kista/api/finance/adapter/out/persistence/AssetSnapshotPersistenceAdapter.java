package com.kista.api.finance.adapter.out.persistence;

import com.kista.api.finance.domain.model.AssetSnapshot;
import com.kista.api.finance.domain.model.FinanceScope;
import com.kista.api.finance.application.port.output.AssetSnapshotPort;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class AssetSnapshotPersistenceAdapter implements AssetSnapshotPort {

    private final FinanceAssetSnapshotJpaRepository jpaRepository;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    @Override
    public List<AssetSnapshot> findMyScope(FinanceScope scope, LocalDate from, LocalDate to, UUID filterUserId) {
        return jpaRepository.findMyScope(scope.userId(), scope.groupId(), from, to, filterUserId).stream()
                .map(FinanceAssetSnapshotEntity::toDomain)
                .toList();
    }

    @Override
    public Optional<AssetSnapshot> findById(UUID id) {
        return jpaRepository.findById(id).map(FinanceAssetSnapshotEntity::toDomain);
    }

    @Override
    public AssetSnapshot save(AssetSnapshot snapshot) {
        FinanceAssetSnapshotEntity entity = FinanceAssetSnapshotEntity.fromModel(snapshot);
        return FinanceAssetSnapshotEntity.toDomain(jpaRepository.save(entity));
    }

    @Override
    public boolean existsInGroupByAccountId(UUID accountId, UUID groupId) {
        return jpaRepository.existsByAccountIdAndGroupId(accountId, groupId);
    }

    @Override
    public boolean existsVisibleByAccountId(UUID accountId, FinanceScope scope) {
        return jpaRepository.existsVisibleByAccountId(accountId, scope.userId(), scope.groupId());
    }

    @Override
    public Optional<AssetSnapshot> findIncludingDeleted(UUID id) {
        return jpaRepository.findIncludingDeleted(id).map(FinanceAssetSnapshotEntity::toDomain);
    }

    @Override
    public void restore(UUID id) {
        jpaRepository.restoreById(id);
    }

    @Override
    public void softDelete(UUID id) {
        jpaRepository.softDeleteById(id, Instant.now(clock));
    }

    @Override
    public void softDeleteByUserId(UUID userId) {
        jpaRepository.softDeleteByUserId(userId, Instant.now(clock));
    }
}
