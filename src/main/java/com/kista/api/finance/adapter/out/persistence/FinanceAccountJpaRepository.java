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
    // HQL의 "(:param IS NULL OR ...)" IS NULL 타입 추론 실패 패턴(다른 finance 리포지토리 참고)을 피하려 네이티브 쿼리 사용.
    @Query(nativeQuery = true, value = "SELECT * FROM finance.finance_accounts WHERE deleted_at IS NULL " +
            "AND ((user_id = :userId AND group_id IS NULL) OR group_id = :currentGroupId)")
    List<FinanceAccountEntity> findMyScope(@Param("userId") UUID userId, @Param("currentGroupId") UUID currentGroupId);

    Optional<FinanceAccountEntity> findByIdAndDeletedAtIsNull(UUID id);

    // 전역 계좌번호 중복 체크(HMAC-SHA256 해시). excludeId 없는 버전은 신규 등록용, 있는 버전은 update 시 자기 자신 제외용.
    boolean existsByAccountNoHashAndDeletedAtIsNull(String accountNoHash);
    boolean existsByAccountNoHashAndDeletedAtIsNullAndIdNot(String accountNoHash, UUID excludeId);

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
