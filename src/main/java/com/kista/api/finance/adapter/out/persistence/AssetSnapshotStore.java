package com.kista.api.finance.adapter.out.persistence;

import com.kista.api.finance.domain.model.AssetSnapshot;
import com.kista.api.finance.domain.model.FinanceScope;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public class AssetSnapshotStore {

    private final FinanceAssetSnapshotJpaRepository jpaRepository;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    // from/to/filterUserId는 선택적 필터 — null이면 무시. entryDate 최신순. scope.groupId()는 무그룹 유저면 null.
    public List<AssetSnapshot> findMyScope(FinanceScope scope, LocalDate from, LocalDate to, UUID filterUserId) {
        return jpaRepository.findMyScope(scope.userId(), scope.groupId(), from, to, filterUserId).stream()
                .map(FinanceAssetSnapshotEntity::toDomain)
                .toList();
    }

    public Optional<AssetSnapshot> findById(UUID id) {
        return jpaRepository.findById(id).map(FinanceAssetSnapshotEntity::toDomain);
    }

    public AssetSnapshot findByIdOrThrow(UUID id) {
        return findById(id).orElseThrow(
                () -> new NoSuchElementException("자산 기록을 찾을 수 없습니다: " + id));
    }

    public AssetSnapshot save(AssetSnapshot snapshot) {
        FinanceAssetSnapshotEntity entity = FinanceAssetSnapshotEntity.fromModel(snapshot);
        return FinanceAssetSnapshotEntity.toDomain(jpaRepository.save(entity));
    }

    // 그 그룹의 활성 기록에 연결된 계좌인가 — 이어 등록 검사
    public boolean existsInGroupByAccountId(UUID accountId, UUID groupId) {
        return jpaRepository.existsByAccountIdAndGroupId(accountId, groupId);
    }

    // 계좌에 연결된 활성 자산 기록이 요청자 범위(내 개인 ∪ 현재 그룹, scope.groupId() null이면 개인만) 안에 있는가 — 계좌 삭제 검사.
    // 범위 밖 연결(그룹을 떠난 사람의 개인 기록이 그룹 계좌를, 그룹 기록이 떠난 사람의 개인 계좌를 가리키는 것)은 요청자가 보지도
    // 풀지도 못하므로 막지 않는다 — 계좌는 소프트 삭제라 그 기록은 계좌 이름을 그대로 보여 준다
    public boolean existsVisibleByAccountId(UUID accountId, FinanceScope scope) {
        return jpaRepository.existsVisibleByAccountId(accountId, scope.userId(), scope.groupId());
    }

    // 삭제 실행 취소용 — 삭제된 행도 조회
    public Optional<AssetSnapshot> findIncludingDeleted(UUID id) {
        return jpaRepository.findIncludingDeleted(id).map(FinanceAssetSnapshotEntity::toDomain);
    }

    // 삭제 실행 취소
    public void restore(UUID id) {
        jpaRepository.restoreById(id);
    }

    public void softDelete(UUID id) {
        jpaRepository.softDeleteById(id, Instant.now(clock));
    }

    // 회원 탈퇴 시 내가 입력한 스냅샷만
    public void softDeleteByUserId(UUID userId) {
        jpaRepository.softDeleteByUserId(userId, Instant.now(clock));
    }

    // 탈퇴 30일 뒤 — 그 사람이 입력했고 이미 소프트 삭제된 행만 하드 삭제
    public void purgeByUserId(UUID userId) {
        jpaRepository.purgeByUserId(userId);
    }
}
