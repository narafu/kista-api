package com.kista.api.user.adapter.out.persistence.settings;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.util.List;
import java.util.UUID;

// package-private — 선언 패키지 외부 직접 접근 금지 (constraints.md 참고)
interface AdminNotificationSettingsJpaRepository extends JpaRepository<AdminNotificationSettingsEntity, UUID> {

    // 관리자 알림 대상 — 탈퇴한 행은 UserEntity의 @SQLRestriction이 뺀다
    @Query("SELECT u.id FROM UserEntity u WHERE u.role = com.kista.api.user.domain.model.UserRole.ADMIN "
            + "AND u.status = com.kista.api.user.domain.model.UserStatus.ACTIVE")
    List<UUID> findActiveAdminIds();
}
