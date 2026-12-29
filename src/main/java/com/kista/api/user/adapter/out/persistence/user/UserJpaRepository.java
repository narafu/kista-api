package com.kista.api.user.adapter.out.persistence.user;

import org.springframework.data.jpa.repository.Lock;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import com.kista.api.user.domain.model.UserRole;
import com.kista.api.user.domain.model.UserStatus;

interface UserJpaRepository extends JpaRepository<UserEntity, UUID> {
    Optional<UserEntity> findByKakaoId(String kakaoId);
    List<UserEntity> findAllByOrderByCreatedAtDesc(); // 관리자 전체 조회 — 최신순
    List<UserEntity> findAllByStatus(UserStatus status); // 상태별 조회 (관리자용)
    @Query("SELECT u.id FROM UserEntity u WHERE u.status = :status")
    List<UUID> findIdsByStatus(@Param("status") UserStatus status); // 상태별 id만 조회
    // 역할·상태가 같은 사용자 행 잠금 조회 — 마지막 관리자 판정을 직렬화한다(동시 강등·삭제가 서로를 보지 못해 0명이 되는 경합 차단). id 순으로 잠가 잠금 순서를 고정한다
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    List<UserEntity> findByRoleAndStatusOrderById(UserRole role, UserStatus status);

    // 상태별 사용자 수 단일 GROUP BY 집계 (관리자 통계용) — countAll+countByStatus×3 직렬 호출 대체
    @Query("SELECT u.status AS status, COUNT(u) AS count FROM UserEntity u GROUP BY u.status")
    List<StatusCountProjection> countGroupByStatus();

    // GROUP BY 프로젝션 — 결과에 없는 상태는 호출측에서 getOrDefault(0)로 처리
    interface StatusCountProjection {
        UserStatus getStatus();
        long getCount();
    }

    // 소프트 삭제와 함께 이메일·텔레그램 연결 정보·접속 시각을 비운다 — 탈퇴한 사용자의 비밀값·연락처·이용 기록을 보관할 이유가 없다(계좌 자격증명과 같은 기준)
    @Modifying
    @Query("UPDATE UserEntity u SET u.deletedAt = :now, u.email = NULL, u.telegramBotToken = NULL, u.telegramChatId = NULL, u.telegramBotUsername = NULL, u.lastAccessedAt = NULL WHERE u.id = :id")
    void softDeleteById(@Param("id") UUID id, @Param("now") Instant now);

    // 접속 시각 열만 바꾼다 — updated_at과 동시에 바뀐 프로필·상태를 건드리지 않는다. 탈퇴한 행은 @SQLRestriction으로 빠진다
    @Modifying
    @Query("UPDATE UserEntity u SET u.lastAccessedAt = :at WHERE u.id = :id")
    void updateLastAccessedAt(@Param("id") UUID id, @Param("at") Instant at);
}
