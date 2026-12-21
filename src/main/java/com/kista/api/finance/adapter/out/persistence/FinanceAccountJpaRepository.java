package com.kista.api.finance.adapter.out.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface FinanceAccountJpaRepository extends JpaRepository<FinanceAccountEntity, UUID> {

    // 폼 선택지·목록용, 활성 행만. 이중축: 내 개인 계좌(group_id IS NULL) ∪ 내 현재 그룹 계좌(group_id = :currentGroupId).
    // nullable 파라미터라 네이티브 쿼리(package-info).
    @Query(nativeQuery = true, value = "SELECT * FROM finance.finance_accounts WHERE deleted_at IS NULL " +
            "AND ((user_id = :userId AND group_id IS NULL) OR group_id = :currentGroupId)")
    List<FinanceAccountEntity> findMyScope(@Param("userId") UUID userId, @Param("currentGroupId") UUID currentGroupId);

    Optional<FinanceAccountEntity> findByIdAndDeletedAtIsNull(UUID id);

    // 장부 안 계좌번호 중복 체크(HMAC-SHA256 해시) — groupId가 있으면 그 그룹 장부, NULL이면 userId 개인 장부의 활성 계좌.
    // 유니크 인덱스 uq_finance_accounts_personal·group_account_no_hash와 같은 범위. excludeId는 자기 자신 제외(CAST 우회는 package-info)
    @Query(nativeQuery = true, value = "SELECT EXISTS (SELECT 1 FROM finance.finance_accounts WHERE account_no_hash = :hash " +
            "AND deleted_at IS NULL AND (CASE WHEN CAST(:groupId AS uuid) IS NULL THEN user_id = :userId AND group_id IS NULL " +
            "ELSE group_id = CAST(:groupId AS uuid) END) AND (CAST(:excludeId AS uuid) IS NULL OR id <> CAST(:excludeId AS uuid)))")
    boolean existsInLedger(@Param("hash") String hash, @Param("userId") UUID userId, @Param("groupId") UUID groupId,
            @Param("excludeId") UUID excludeId);

    // 삭제 실행 취소
    @Modifying
    @Query("UPDATE FinanceAccountEntity a SET a.deletedAt = NULL WHERE a.id = :id")
    void restoreById(@Param("id") UUID id);

    @Modifying
    @Query("UPDATE FinanceAccountEntity a SET a.deletedAt = :now WHERE a.id = :id")
    void softDeleteById(@Param("id") UUID id, @Param("now") Instant now);

    // 회원 탈퇴 시 그 사람이 만든 그룹 공유 계좌(삭제된 행 포함)를 그 그룹의 현재 OWNER(가장 먼저 합류한 OWNER)에게 넘긴다.
    // 활성 OWNER가 없는(사라진) 그룹의 행은 대상이 아니다
    @Modifying
    @Query(nativeQuery = true, value = "UPDATE finance.finance_accounts a SET user_id = o.user_id " +
            "FROM (SELECT DISTINCT ON (m.group_id) m.group_id, m.user_id FROM finance.finance_group_members m " +
            "JOIN finance.finance_groups g ON g.id = m.group_id " +
            "WHERE m.role = 'OWNER' AND m.deleted_at IS NULL AND g.deleted_at IS NULL ORDER BY m.group_id, m.joined_at) o " +
            "WHERE a.group_id = o.group_id AND a.user_id = :userId")
    void reassignGroupOwned(@Param("userId") UUID userId);

    @Modifying
    @Query("UPDATE FinanceAccountEntity a SET a.deletedAt = :now WHERE a.userId = :userId AND a.deletedAt IS NULL")
    void softDeleteByUserId(@Param("userId") UUID userId, @Param("now") Instant now);
}
