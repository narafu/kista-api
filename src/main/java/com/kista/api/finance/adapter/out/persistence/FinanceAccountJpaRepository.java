package com.kista.api.finance.adapter.out.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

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

    // 넘기기 전에 탈퇴자가 등록한 공유 계좌(쓰고 있는 것·지운 것 모두)의 개인정보를 비운다 — 넘긴 뒤에는 누가 입력했는지 알 수 없다
    @Modifying
    @Query(nativeQuery = true, value = "UPDATE finance.finance_accounts SET account_no = NULL, account_no_hash = NULL, owner = NULL, memo = NULL " +
            "WHERE group_id = :groupId AND user_id = :userId")
    void anonymizeGroupOwned(@Param("groupId") UUID groupId, @Param("userId") UUID userId);

    // before 전에 지운 계좌의 계좌번호를 비운다 — 이미 비운 행은 세지 않는다
    @Transactional // 스케줄러가 트랜잭션 없이 부른다
    @Modifying
    @Query(nativeQuery = true, value = "UPDATE finance.finance_accounts SET account_no = NULL, account_no_hash = NULL " +
            "WHERE deleted_at < :before AND (account_no IS NOT NULL OR account_no_hash IS NOT NULL)")
    int blankAccountNoDeletedBefore(@Param("before") Instant before);

    // 회원 탈퇴 시 그 사람이 만든 그룹 공유 계좌(삭제된 행 포함)를 넘겨받을 사람 앞으로 바꾼다
    @Modifying
    @Query("UPDATE FinanceAccountEntity e SET e.userId = :toUserId WHERE e.groupId = :groupId AND e.userId = :fromUserId")
    void reassignGroupOwned(@Param("groupId") UUID groupId, @Param("fromUserId") UUID fromUserId, @Param("toUserId") UUID toUserId);

    // 회원 탈퇴 — 계좌번호·해시도 비운다. 탈퇴 전에 따로 지운 계좌도 대상이고 그 삭제 시각은 유지한다(단건 삭제는 실행 취소가 있어 비우지 않는다)
    @Modifying
    @Query("UPDATE FinanceAccountEntity a SET a.deletedAt = COALESCE(a.deletedAt, :now), a.accountNo = NULL, a.accountNoHash = NULL WHERE a.userId = :userId")
    void softDeleteByUserId(@Param("userId") UUID userId, @Param("now") Instant now);

    // 자산 기록이 참조하지 않는 탈퇴 사용자의 소프트 삭제 계좌를 하드 삭제한다
    @Modifying
    @Query(nativeQuery = true, value = """
            DELETE FROM finance.finance_accounts a WHERE a.user_id = :userId AND a.deleted_at IS NOT NULL
              AND NOT EXISTS (SELECT 1 FROM finance.finance_asset_snapshots s WHERE s.account_id = a.id)
            """)
    void purgeByUserId(@Param("userId") UUID userId);

    // 지우지 못하고 남은 계좌의 개인정보를 비운다 — 반환: 남은 계좌 수
    @Modifying
    @Query(nativeQuery = true, value = "UPDATE finance.finance_accounts SET account_no = NULL, account_no_hash = NULL, owner = NULL, memo = NULL " +
            "WHERE user_id = :userId AND deleted_at IS NOT NULL")
    int anonymizeRemaining(@Param("userId") UUID userId);
}
