package com.kista.api.finance.adapter.out.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface FinanceAssetSnapshotJpaRepository extends JpaRepository<FinanceAssetSnapshotEntity, UUID> {

    // from/to/filterUserId는 선택적 필터 — null이면 무시(CAST 우회는 package-info). entryDate 최신순(자산 목록 순서).
    // 이중축: 내 개인 스냅샷(group_id IS NULL) ∪ 내 현재 그룹 스냅샷(group_id = :currentGroupId).
    @Query(nativeQuery = true, value = "SELECT * FROM finance.finance_asset_snapshots WHERE deleted_at IS NULL " +
            "AND ((user_id = :userId AND group_id IS NULL) OR group_id = :currentGroupId) " +
            "AND (CAST(:from AS date) IS NULL OR entry_date >= CAST(:from AS date)) " +
            "AND (CAST(:to AS date) IS NULL OR entry_date <= CAST(:to AS date)) " +
            "AND (:filterUserId IS NULL OR user_id = :filterUserId) " +
            "ORDER BY entry_date DESC, id DESC")
    List<FinanceAssetSnapshotEntity> findMyScope(@Param("userId") UUID userId, @Param("currentGroupId") UUID currentGroupId,
            @Param("from") LocalDate from, @Param("to") LocalDate to, @Param("filterUserId") UUID filterUserId);

    boolean existsByAccountIdAndGroupId(UUID accountId, UUID groupId);

    // 계좌에 연결된 활성 기록이 요청자 범위(findMyScope와 같은 이중축) 안에 있는가
    @Query(nativeQuery = true, value = "SELECT EXISTS (SELECT 1 FROM finance.finance_asset_snapshots WHERE account_id = :accountId " +
            "AND deleted_at IS NULL AND ((user_id = :userId AND group_id IS NULL) OR group_id = :currentGroupId))")
    boolean existsVisibleByAccountId(@Param("accountId") UUID accountId, @Param("userId") UUID userId,
            @Param("currentGroupId") UUID currentGroupId);

    // 삭제 실행 취소용 — 엔티티 @SQLRestriction이 네이티브 쿼리엔 적용되지 않아 삭제된 행도 조회된다
    @Query(nativeQuery = true, value = "SELECT * FROM finance.finance_asset_snapshots WHERE id = :id")
    Optional<FinanceAssetSnapshotEntity> findIncludingDeleted(@Param("id") UUID id);

    // 삭제 실행 취소 — @SQLRestriction을 피하려 네이티브 UPDATE
    @Modifying
    @Query(nativeQuery = true, value = "UPDATE finance.finance_asset_snapshots SET deleted_at = NULL WHERE id = :id")
    void restoreById(@Param("id") UUID id);

    @Modifying
    @Query("UPDATE FinanceAssetSnapshotEntity s SET s.deletedAt = :now WHERE s.id = :id")
    void softDeleteById(@Param("id") UUID id, @Param("now") Instant now);

    @Modifying
    @Query("UPDATE FinanceAssetSnapshotEntity s SET s.deletedAt = :now WHERE s.userId = :userId AND s.deletedAt IS NULL")
    void softDeleteByUserId(@Param("userId") UUID userId, @Param("now") Instant now);

    // 탈퇴 사용자가 입력한 소프트 삭제 행을 하드 삭제한다
    @Modifying
    @Query(nativeQuery = true, value = "DELETE FROM finance.finance_asset_snapshots WHERE user_id = :userId AND deleted_at IS NOT NULL")
    void purgeByUserId(@Param("userId") UUID userId);
}
