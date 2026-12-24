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

interface FinanceTransactionJpaRepository extends JpaRepository<FinanceTransactionEntity, UUID> {

    // from/to는 선택적 필터 — null이면 무시(CAST 우회는 package-info). 이중축: 내 개인 데이터(group_id IS NULL)
    // ∪ 내 현재 그룹 데이터(group_id = :currentGroupId). currentGroupId가 null로 바인딩되면 그 항은 자동 소거된다.
    // 집계·미리보기 입력이라 순서를 보장하지 않는다(목록은 findPage)
    @Query(nativeQuery = true, value = "SELECT * FROM finance.finance_transactions WHERE deleted_at IS NULL " +
            "AND ((user_id = :userId AND group_id IS NULL) OR group_id = :currentGroupId) " +
            "AND (CAST(:from AS date) IS NULL OR transaction_date >= CAST(:from AS date)) " +
            "AND (CAST(:to AS date) IS NULL OR transaction_date <= CAST(:to AS date))")
    List<FinanceTransactionEntity> findMyScope(@Param("userId") UUID userId, @Param("currentGroupId") UUID currentGroupId,
            @Param("from") LocalDate from, @Param("to") LocalDate to);

    // 삭제 실행 취소용 — 엔티티 @SQLRestriction이 네이티브 쿼리엔 적용되지 않아 삭제된 행도 조회된다
    @Query(nativeQuery = true, value = "SELECT * FROM finance.finance_transactions WHERE id = :id")
    Optional<FinanceTransactionEntity> findIncludingDeleted(@Param("id") UUID id);

    // 삭제 실행 취소 — @SQLRestriction을 피하려 네이티브 UPDATE
    @Modifying
    @Query(nativeQuery = true, value = "UPDATE finance.finance_transactions SET deleted_at = NULL WHERE id = :id")
    void restoreById(@Param("id") UUID id);

    @Modifying
    @Query("UPDATE FinanceTransactionEntity t SET t.deletedAt = :now WHERE t.id = :id")
    void softDeleteById(@Param("id") UUID id, @Param("now") Instant now);

    @Modifying
    @Query("UPDATE FinanceTransactionEntity t SET t.deletedAt = :now WHERE t.userId = :userId AND t.deletedAt IS NULL")
    void softDeleteByUserId(@Param("userId") UUID userId, @Param("now") Instant now);

    // 탈퇴 사용자가 입력한 소프트 삭제 행을 하드 삭제한다
    @Modifying
    @Query(nativeQuery = true, value = "DELETE FROM finance.finance_transactions WHERE user_id = :userId AND deleted_at IS NOT NULL")
    void purgeByUserId(@Param("userId") UUID userId);
}
