package com.kista.api.finance.adapter.out.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

interface FinanceGroupInvitationJpaRepository extends JpaRepository<FinanceGroupInvitationEntity, UUID> {

    Optional<FinanceGroupInvitationEntity> findByCode(String code);

    // 대기 중이고 만료 전인 초대만 응답 상태로 바꾼다 — 갱신 건수 0이면 이미 처리됐거나 만료(동시 수락은 한 요청만 1)
    @Modifying(flushAutomatically = true)
    @Query(nativeQuery = true, value = "UPDATE finance.finance_group_invitations SET status = :status, invitee_user_id = :inviteeUserId, " +
            "updated_at = :now WHERE id = :id AND status = 'PENDING' AND expires_at > :now AND deleted_at IS NULL")
    int respondToPending(@Param("id") UUID id, @Param("status") String status, @Param("inviteeUserId") UUID inviteeUserId,
            @Param("now") Instant now);

    // 그룹의 대기 중 초대 만료 — invitedBy NULL이면 그룹 전체
    @Modifying(flushAutomatically = true)
    @Query(nativeQuery = true, value = "UPDATE finance.finance_group_invitations SET status = 'EXPIRED', updated_at = :now " +
            "WHERE group_id = :groupId AND status = 'PENDING' AND deleted_at IS NULL " +
            "AND (CAST(:invitedBy AS uuid) IS NULL OR invited_by = CAST(:invitedBy AS uuid))")
    void expirePending(@Param("groupId") UUID groupId, @Param("invitedBy") UUID invitedBy, @Param("now") Instant now);

    // 끝난 지 오래된 초대를 limit건까지 하드 삭제 — deleted_at이 있는 행도 함께 지운다
    @Transactional // 스케쥴러가 트랜잭션 밖에서 부른다 — 호출마다 커밋
    @Modifying
    @Query(nativeQuery = true, value = """
            DELETE FROM finance.finance_group_invitations WHERE id IN (
                SELECT id FROM finance.finance_group_invitations
                WHERE expires_at < :before OR (status IN ('ACCEPTED', 'DECLINED') AND updated_at < :before)
                LIMIT :limit)
            """)
    int deleteFinished(@Param("before") Instant before, @Param("limit") int limit);

    @Modifying
    @Query(nativeQuery = true, value = "DELETE FROM finance.finance_group_invitations WHERE invited_by = :userId OR invitee_user_id = :userId")
    void deleteByUserId(@Param("userId") UUID userId);
}
