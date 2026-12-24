package com.kista.tradingcore.account.adapter.out.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

interface AccountJpaRepository extends JpaRepository<AccountEntity, UUID> {

    List<AccountEntity> findAllByOrderByCreatedAtDesc(); // 관리자 전체 조회 — 최신순
    List<AccountEntity> findByUserId(UUID userId);

    int countByUserId(UUID userId);

    // 전역 계좌번호 중복 체크 — deleted_at IS NULL인 활성 계좌만 대상
    boolean existsByAccountNoHashAndDeletedAtIsNull(String accountNoHash);

    // 소프트 삭제와 함께 자격증명(계좌번호·키·시크릿·해시)을 비운다 — 지운 계좌의 키를 보관할 이유가 없다(11 T6)
    @Modifying
    @Query("UPDATE AccountEntity a SET a.deletedAt = :now, a.accountNo = NULL, a.appKey = NULL, a.secretKey = NULL, a.accountNoHash = NULL WHERE a.id = :id")
    void softDeleteById(@Param("id") UUID id, @Param("now") Instant now);

    @Modifying
    @Query("UPDATE AccountEntity a SET a.deletedAt = :now, a.accountNo = NULL, a.appKey = NULL, a.secretKey = NULL, a.accountNoHash = NULL WHERE a.userId = :userId AND a.deletedAt IS NULL")
    void softDeleteByUserId(@Param("userId") UUID userId, @Param("now") Instant now);

    // 지운 행은 @SQLRestriction에 가려져 네이티브로 고친다
    @Modifying
    @Query(nativeQuery = true, value = "UPDATE trading.accounts SET nickname = :nickname WHERE user_id = :userId AND deleted_at IS NOT NULL")
    void renameDeletedByUserId(@Param("userId") UUID userId, @Param("nickname") String nickname);
}
