package com.kista.api.user.adapter.out.persistence.settings;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

// package-private — 선언 패키지 외부 직접 접근 금지 (constraints.md 참고)
interface AdminNotificationSettingsJpaRepository extends JpaRepository<AdminNotificationSettingsEntity, UUID> {

    // 관리자 알림 대상 — 탈퇴한 행은 UserEntity의 @SQLRestriction이 뺀다
    @Query("SELECT u.id FROM UserEntity u WHERE u.role = com.kista.api.user.domain.model.UserRole.ADMIN "
            + "AND u.status = com.kista.api.user.domain.model.UserStatus.ACTIVE AND u.signupPendingAt IS NULL")
    List<UUID> findActiveAdminIds();

    // 관리자 행 잠금 — 설정 변경을 강등·탈퇴와 한 줄로 세운다
    @Query(nativeQuery = true, value = "SELECT id FROM public.users WHERE id = :id AND role = 'ADMIN' AND deleted_at IS NULL FOR UPDATE")
    Optional<UUID> lockAdminById(@Param("id") UUID id);

    // JPQL 벌크 delete — deleteById는 SELECT 뒤 지워 동시 요청이 먼저 지우면 ObjectOptimisticLockingFailureException이 난다(RefreshTokenJpaRepository와 같은 이유)
    @Modifying
    @Query("DELETE FROM AdminNotificationSettingsEntity e WHERE e.userId = :userId")
    void deleteByUserId(@Param("userId") UUID userId);
}
