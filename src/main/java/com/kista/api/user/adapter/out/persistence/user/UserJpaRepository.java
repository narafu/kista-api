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
    // 역할·상태가 같은 사용자 행 잠금 조회 — 마지막 관리자 판정을 직렬화한다(동시 강등·삭제가 서로를 보지 못해 0명이 되는 경합 차단). id 순으로 잠가 잠금 순서를 고정한다. 동의 전 관리자 seed는 관리자 기능을 쓰지 못하므로 세지 않는다
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    List<UserEntity> findByRoleAndStatusAndSignupPendingAtIsNullOrderById(UserRole role, UserStatus status);

    // 상태별 사용자 수 단일 GROUP BY 집계 (관리자 통계용, 동의 전 신규 제외) — countAll+countByStatus×3 직렬 호출 대체
    @Query("SELECT u.status AS status, COUNT(u) AS count FROM UserEntity u WHERE u.signupPendingAt IS NULL GROUP BY u.status")
    List<StatusCountProjection> countGroupByStatus();

    // GROUP BY 프로젝션 — 결과에 없는 상태는 호출측에서 getOrDefault(0)로 처리
    interface StatusCountProjection {
        UserStatus getStatus();
        long getCount();
    }

    // 소프트 삭제와 함께 텔레그램 연결 정보를 비운다 — 탈퇴한 사용자의 비밀값·연락처를 보관할 이유가 없다(계좌 자격증명과 같은 기준)
    @Modifying
    @Query("UPDATE UserEntity u SET u.deletedAt = :now, u.telegramBotToken = NULL, u.telegramChatId = NULL, u.telegramBotUsername = NULL WHERE u.id = :id")
    void softDeleteById(@Param("id") UUID id, @Param("now") Instant now);

    // 사용자 행 잠금 — 동의·가입 취소·정리를 한 줄로 세운다. 엔티티 잠금 조회는 이미 읽은 엔티티를 새로 고치지 않을 수 있어 id만 읽는다
    @Query(nativeQuery = true, value = "SELECT id FROM public.users WHERE id = :id AND deleted_at IS NULL FOR UPDATE")
    Optional<UUID> lockById(@Param("id") UUID id);

    // clearAutomatically: 커밋 뒤 가입 알림 리스너가 같은 영속성 컨텍스트에서 바뀐 상태를 다시 읽어야 한다
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("UPDATE UserEntity u SET u.status = :status, u.signupPendingAt = NULL WHERE u.id = :id AND u.signupPendingAt IS NOT NULL")
    int completeSignup(@Param("id") UUID id, @Param("status") UserStatus status);

    @Query("SELECT u.id FROM UserEntity u WHERE u.signupPendingAt < :before AND u.role <> com.kista.api.user.domain.model.UserRole.ADMIN ORDER BY u.signupPendingAt")
    List<UUID> findSignupPendingBefore(@Param("before") Instant before);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("DELETE FROM UserEntity u WHERE u.id = :id AND u.signupPendingAt IS NOT NULL")
    int deleteSignupPending(@Param("id") UUID id);

    // 탈퇴한 행은 @SQLRestriction에 가려져 네이티브로 읽는다
    @Query(nativeQuery = true, value = "SELECT id FROM public.users WHERE deleted_at < :before " +
            "AND kakao_id NOT LIKE :anonymizedPattern ORDER BY deleted_at")
    List<UUID> findWithdrawnBefore(@Param("before") Instant before, @Param("anonymizedPattern") String anonymizedPattern);

    @Modifying
    @Query(nativeQuery = true, value = "UPDATE public.users SET kakao_id = :anonymizedKakaoId, nickname = NULL, " +
            "telegram_bot_token = NULL, telegram_chat_id = NULL, telegram_bot_username = NULL WHERE id = :id AND deleted_at IS NOT NULL")
    int anonymizeWithdrawn(@Param("id") UUID id, @Param("anonymizedKakaoId") String anonymizedKakaoId);
}
