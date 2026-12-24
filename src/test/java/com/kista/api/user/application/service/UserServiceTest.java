package com.kista.api.user.application.service;

import com.kista.api.notify.application.port.output.UserNotificationPort;
import com.kista.api.support.DomainFixtures;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.kista.api.user.adapter.out.kakao.KakaoOAuthAdapter;
import com.kista.api.user.adapter.out.persistence.auth.RefreshTokenStore;
import com.kista.api.user.adapter.out.redis.RedisBlacklistAdapter;
import com.kista.api.user.domain.model.KakaoUserInfo;
import com.kista.shared.support.FixedClockTestConfig;
import com.kista.api.user.config.AdminBootstrapProperties;
import com.kista.api.user.application.event.NewUserRegisteredEvent;
import com.kista.api.user.application.event.UserApprovedEvent;
import com.kista.api.user.application.event.UserReappliedEvent;
import com.kista.api.user.application.event.UserRejectedEvent;
import com.kista.api.user.application.port.output.*; import com.kista.tradingcore.trading.application.port.output.*;
import com.kista.api.user.config.AdminBootstrapProperties;
import com.kista.api.user.domain.auth.TokenConstants;
import com.kista.api.user.domain.model.User;
import com.kista.api.user.domain.model.UserRole;
import com.kista.api.user.domain.model.UserStatus;
import com.kista.shared.kernel.NotificationChannel;
import com.kista.shared.support.FixedClockTestConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("UserService 단위 테스트")
class UserServiceTest {

    @Mock UserPort userPort;
    @Mock UserCascadeDeleter userCascadeDeleter;
    @Mock UserNotificationPort notificationPort;
    @Mock ApplicationEventPublisher eventPublisher;
    @Mock AdminBootstrapProperties bootstrapProps;
    @Mock KakaoOAuthAdapter kakaoOAuthAdapter;
    @Mock RedisBlacklistAdapter redisBlacklistAdapter;
    @Mock RefreshTokenStore refreshTokenStore;
    @Mock ApprovalPolicyPort approvalPolicyPort;
    @Mock ObjectProvider<UserService> userServiceProvider;
    @Mock AdminSeedPromoter adminSeedPromoter;

    UserService userService;

    @BeforeEach
    void setUpRuntimeSettings() {
        userService = new UserService(userPort, userCascadeDeleter, eventPublisher, bootstrapProps,
                kakaoOAuthAdapter, redisBlacklistAdapter, approvalPolicyPort, userServiceProvider,
                adminSeedPromoter, FixedClockTestConfig.FIXED);
        lenient().when(approvalPolicyPort.approvalRequiredForUpdate()).thenReturn(true);
        lenient().when(userServiceProvider.getObject()).thenReturn(userService);
    }

    @Test
    void reapplyAvailableAt_active는_승인설정을_조회하지_않고_null() {
        User active = DomainFixtures.userWithStatus(UUID.randomUUID(), UserStatus.ACTIVE);

        assertThat(userService.reapplyAvailableAt(active)).isNull();
        verifyNoInteractions(approvalPolicyPort);
    }

    @Test
    void reapplyAvailableAt_rejected는_승인설정을_조회하지_않고_24시간_후() {
        Instant t = Instant.now(FixedClockTestConfig.FIXED);
        User rejected = rejectedUser(UUID.randomUUID()).withStatus(UserStatus.REJECTED, t);

        assertThat(userService.reapplyAvailableAt(rejected)).isEqualTo(t.plus(User.REJECTED_REAPPLY_COOLDOWN));
        verifyNoInteractions(approvalPolicyPort);
    }

    @Test
    void reapplyAvailableAt_pending은_승인설정에_따라_결정() {
        Instant t = Instant.now(FixedClockTestConfig.FIXED);
        User pending = pendingUser(UUID.randomUUID()).withStatus(UserStatus.PENDING, t);
        when(approvalPolicyPort.approvalRequired()).thenReturn(true, false);

        assertThat(userService.reapplyAvailableAt(pending)).isEqualTo(t.plus(User.PENDING_REAPPLY_COOLDOWN));
        assertThat(userService.reapplyAvailableAt(pending)).isNull();
    }

    private User pendingUser(UUID id) {
        // lastReappliedAt=null → 쿨다운 없음 (신규 PENDING)
        return DomainFixtures.userWithStatus(id, UserStatus.PENDING, (Instant) null);
    }

    private User rejectedUser(UUID id) {
        // 25h 전 거절 → 24h 쿨다운 경과
        return DomainFixtures.userWithStatus(id, UserStatus.REJECTED,
                Instant.now(FixedClockTestConfig.FIXED).minus(25, ChronoUnit.HOURS));
    }

    private User pendingUserWithCooldown(UUID id, Instant lastReappliedAt) {
        return DomainFixtures.userWithStatus(id, UserStatus.PENDING, lastReappliedAt);
    }

    private User rejectedUserWithCooldown(UUID id, Instant lastReappliedAt) {
        return DomainFixtures.userWithStatus(id, UserStatus.REJECTED, lastReappliedAt);
    }

    @Test
    @DisplayName("신규 사용자 등록 시 PENDING 저장 + 커밋 후 알림 이벤트 발행")
    void register_new_user_saves_pending_and_publishes_event() {
        UUID uid = UUID.randomUUID();
        when(userPort.findByKakaoId("kakao-123")).thenReturn(Optional.empty());
        when(userPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        User result = userService.register("kakao-123", "홍길동", uid, null);

        assertThat(result.status()).isEqualTo(UserStatus.PENDING);
        assertThat(result.id()).isEqualTo(uid);
        verify(eventPublisher).publishEvent(any(NewUserRegisteredEvent.class));
        verify(notificationPort, never()).notifyNewUser(any()); // 직접 호출하지 않음
    }

    @Test
    @DisplayName("승인 불필요 시 일반 신규 사용자를 ACTIVE로 등록")
    void register_normalUser_whenApprovalNotRequired_returnsActiveUser() {
        UUID uid = UUID.randomUUID();
        when(approvalPolicyPort.approvalRequiredForUpdate()).thenReturn(false);
        when(userPort.findByKakaoId("kakao-active")).thenReturn(Optional.empty());
        when(userPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        User result = userService.register("kakao-active", "즉시가입", uid, null);

        assertThat(result.role()).isEqualTo(UserRole.USER);
        assertThat(result.status()).isEqualTo(UserStatus.ACTIVE);
        verify(eventPublisher).publishEvent(any(NewUserRegisteredEvent.class));
    }

    @Test
    @DisplayName("기존 사용자 등록 요청 시 기존 사용자 반환 (중복 저장 없음)")
    void register_existing_user_returns_without_saving() {
        UUID uid = UUID.randomUUID();
        User existing = pendingUser(uid);
        when(userPort.findByKakaoId("kakao-123")).thenReturn(Optional.of(existing));

        User result = userService.register("kakao-123", "홍길동", uid, null);

        assertThat(result).isEqualTo(existing);
        verify(userPort, never()).save(any());
        verify(eventPublisher, never()).publishEvent(any(Object.class)); // any()는 ApplicationEvent 오버로드로 해석돼 record 이벤트를 놓친다
    }

    @Test
    @DisplayName("REJECTED 상태 사용자 재신청 시 PENDING 전환 + 이벤트 발행 (직접 알림 호출 없음)")
    void reapply_rejected_user_sets_pending_and_notifies() {
        UUID userId = UUID.randomUUID();
        when(userPort.findByIdOrThrow(userId)).thenReturn(rejectedUser(userId));
        when(userPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        userService.reapply(userId);

        verify(userPort).save(argThat(u ->
                u.status() == UserStatus.PENDING && u.lastReappliedAt() != null));
        verify(eventPublisher).publishEvent(any(UserReappliedEvent.class));
        verify(redisBlacklistAdapter).markClaimsChanged(userId, TokenConstants.REVOCATION_TTL);
        verify(eventPublisher, never()).publishEvent(any(UserApprovedEvent.class));
        verify(notificationPort, never()).notifyNewUser(any());
    }

    @Test
    @DisplayName("승인 불필요 시 REJECTED 사용자는 재신청하면 ACTIVE 전환")
    void reapply_rejected_whenApprovalNotRequired_setsActive() {
        UUID userId = UUID.randomUUID();
        when(approvalPolicyPort.approvalRequiredForUpdate()).thenReturn(false);
        when(userPort.findByIdOrThrow(userId)).thenReturn(rejectedUser(userId));
        when(userPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        userService.reapply(userId);

        verify(userPort).save(argThat(u ->
                u.status() == UserStatus.ACTIVE && u.lastReappliedAt() != null));
        verify(eventPublisher).publishEvent(any(UserApprovedEvent.class));
        verify(eventPublisher, never()).publishEvent(any(UserReappliedEvent.class));
    }

    @Test
    @DisplayName("승인 필요 시 REJECTED 사용자는 재신청하면 PENDING 전환")
    void reapply_rejected_whenApprovalRequired_setsPending() {
        UUID userId = UUID.randomUUID();
        when(userPort.findByIdOrThrow(userId)).thenReturn(rejectedUser(userId));
        when(userPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        userService.reapply(userId);

        verify(userPort).save(argThat(u -> u.status() == UserStatus.PENDING));
        verify(eventPublisher).publishEvent(any(UserReappliedEvent.class));
        verify(eventPublisher, never()).publishEvent(any(UserApprovedEvent.class));
    }

    @Test
    @DisplayName("승인 불필요 시 쿨다운 중인 PENDING 사용자도 재신청하면 ACTIVE 전환")
    void reapply_pendingWithinCooldown_whenApprovalNotRequired_setsActive() {
        UUID userId = UUID.randomUUID();
        when(approvalPolicyPort.approvalRequiredForUpdate()).thenReturn(false);
        when(userPort.findByIdOrThrow(userId)).thenReturn(
                pendingUserWithCooldown(userId, Instant.now(FixedClockTestConfig.FIXED).minus(30, ChronoUnit.MINUTES)));
        when(userPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        userService.reapply(userId);

        verify(userPort).save(argThat(u -> u.status() == UserStatus.ACTIVE));
        verify(eventPublisher).publishEvent(any(UserApprovedEvent.class));
        verify(eventPublisher, never()).publishEvent(any(UserReappliedEvent.class));
    }

    @Test
    @DisplayName("PENDING 1시간 이내 재신청 시 CooldownException")
    void reapply_pending_within_1h_throws_cooldown() {
        UUID userId = UUID.randomUUID();
        // 30분 전에 마지막 재신청
        when(userPort.findByIdOrThrow(userId)).thenReturn(
                pendingUserWithCooldown(userId, Instant.now(FixedClockTestConfig.FIXED).minus(30, ChronoUnit.MINUTES)));

        assertThatThrownBy(() -> userService.reapply(userId))
                .isInstanceOf(User.CooldownException.class);
    }

    @Test
    @DisplayName("PENDING 1시간 경과 후 재신청 성공 + 이벤트 발행")
    void reapply_pending_after_1h_succeeds() {
        UUID userId = UUID.randomUUID();
        when(userPort.findByIdOrThrow(userId)).thenReturn(
                pendingUserWithCooldown(userId, Instant.now(FixedClockTestConfig.FIXED).minus(2, ChronoUnit.HOURS)));
        when(userPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        userService.reapply(userId);

        verify(userPort).save(argThat(u ->
                u.status() == UserStatus.PENDING && u.lastReappliedAt() != null));
        verify(eventPublisher).publishEvent(any(UserReappliedEvent.class));
        verify(notificationPort, never()).notifyNewUser(any());
    }

    @Test
    @DisplayName("PENDING lastReappliedAt=null 이면 즉시 재신청 허용")
    void reapply_pending_null_lastReappliedAt_succeeds() {
        UUID userId = UUID.randomUUID();
        when(userPort.findByIdOrThrow(userId)).thenReturn(pendingUser(userId));
        when(userPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        userService.reapply(userId);

        verify(userPort).save(argThat(u -> u.status() == UserStatus.PENDING));
    }

    @Test
    @DisplayName("REJECTED 24시간 이내 재신청 시 CooldownException")
    void reapply_rejected_within_24h_throws_cooldown() {
        UUID userId = UUID.randomUUID();
        when(userPort.findByIdOrThrow(userId)).thenReturn(
                rejectedUserWithCooldown(userId, Instant.now(FixedClockTestConfig.FIXED).minus(1, ChronoUnit.HOURS)));

        assertThatThrownBy(() -> userService.reapply(userId))
                .isInstanceOf(User.CooldownException.class);
    }

    @Test
    @DisplayName("REJECTED lastReappliedAt=null 이면 즉시 재신청 허용 (기존 DB 사용자)")
    void reapply_rejected_null_lastReappliedAt_succeeds() {
        UUID userId = UUID.randomUUID();
        User user = DomainFixtures.userWithStatus(userId, UserStatus.REJECTED, (Instant) null);
        when(userPort.findByIdOrThrow(userId)).thenReturn(user);
        when(userPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        userService.reapply(userId);

        verify(userPort).save(argThat(u -> u.status() == UserStatus.PENDING));
    }

    @Test
    @DisplayName("거절 시 lastReappliedAt 갱신 (24h 카운트다운 시작)")
    void reject_sets_lastReappliedAt() {
        UUID userId = UUID.randomUUID();
        when(userPort.findByIdOrThrow(userId)).thenReturn(pendingUser(userId));
        when(userPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        userService.reject(userId);

        verify(userPort).save(argThat(u ->
                u.status() == UserStatus.REJECTED && u.lastReappliedAt() != null));
    }

    @Test
    @DisplayName("승인 시 ACTIVE 전환 + 이벤트 발행 (직접 알림 호출 없음)")
    void approve_sets_active_and_notifies() {
        UUID userId = UUID.randomUUID();
        when(userPort.findByIdOrThrow(userId)).thenReturn(pendingUser(userId));
        when(userPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        userService.approve(userId);

        verify(userPort).save(argThat(u -> u.status() == UserStatus.ACTIVE));
        verify(eventPublisher).publishEvent(any(UserApprovedEvent.class));
        verify(redisBlacklistAdapter).markClaimsChanged(userId, TokenConstants.REVOCATION_TTL);
        verify(notificationPort, never()).notifyApproved(any());
    }

    @Test
    @DisplayName("REJECTED 사용자 승인 시 ACTIVE 전환 (공식 전이)")
    void approve_rejectedUser_setsActive() {
        UUID userId = UUID.randomUUID();
        when(userPort.findByIdOrThrow(userId)).thenReturn(rejectedUser(userId));
        when(userPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        userService.approve(userId);

        verify(userPort).save(argThat(u -> u.status() == UserStatus.ACTIVE));
        verify(eventPublisher).publishEvent(any(UserApprovedEvent.class));
    }

    @Test
    @DisplayName("이미 ACTIVE인 사용자 승인 시 AlreadyActiveException — 저장·이벤트 없음")
    void approve_activeUser_throws() {
        UUID userId = UUID.randomUUID();
        when(userPort.findByIdOrThrow(userId)).thenReturn(pendingUser(userId).withStatus(UserStatus.ACTIVE));

        assertThatThrownBy(() -> userService.approve(userId)).isInstanceOf(User.AlreadyActiveException.class);

        verify(userPort, never()).save(any());
        verify(eventPublisher, never()).publishEvent(any(Object.class)); // any()는 ApplicationEvent 오버로드로 해석돼 record 이벤트를 놓친다
    }

    @Test
    @DisplayName("거절 시 REJECTED 전환 + 이벤트 발행 (직접 알림 호출 없음)")
    void reject_sets_rejected_and_notifies() {
        UUID userId = UUID.randomUUID();
        when(userPort.findByIdOrThrow(userId)).thenReturn(pendingUser(userId));
        when(userPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        userService.reject(userId);

        verify(userPort).save(argThat(u -> u.status() == UserStatus.REJECTED));
        verify(eventPublisher).publishEvent(any(UserRejectedEvent.class));
        verify(notificationPort, never()).notifyRejected(any());
    }

    @Test
    @DisplayName("거절 시 상태 변경 시각만 기록하고 블랙리스트·RT 삭제는 하지 않는다")
    void reject_marksClaimsChanged_withoutBlacklistOrRtDelete() {
        UUID userId = UUID.randomUUID();
        when(userPort.findByIdOrThrow(userId)).thenReturn(pendingUser(userId));
        when(userPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        userService.reject(userId);

        verify(redisBlacklistAdapter).markClaimsChanged(userId, TokenConstants.REVOCATION_TTL);
        verify(redisBlacklistAdapter, never()).add(any(), any());
        verify(refreshTokenStore, never()).deleteAllByUserId(any());
    }

    @Test
    @DisplayName("역할 변경 시 저장 후 role 변경 시각을 블랙리스트에 기록 (이전 발급 AT stale 판정 기준)")
    void changeRole_savesRoleAndMarksRoleChanged() {
        UUID userId = UUID.randomUUID();
        when(userPort.findByIdOrThrow(userId)).thenReturn(DomainFixtures.userWithStatus(userId, UserStatus.ACTIVE, UserRole.USER));
        when(userPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        assertThat(userService.changeRole(userId, UserRole.ADMIN)).isTrue();

        verify(userPort).save(argThat(u -> u.role() == UserRole.ADMIN));
        verify(redisBlacklistAdapter).markClaimsChanged(userId, TokenConstants.REVOCATION_TTL);
    }

    @Test
    @DisplayName("이미 그 역할이면 저장·AT 무효화 없이 false")
    void changeRole_sameRole_returnsFalseWithoutSave() {
        UUID userId = UUID.randomUUID();
        when(userPort.findByIdOrThrow(userId)).thenReturn(DomainFixtures.userWithStatus(userId, UserStatus.ACTIVE, UserRole.USER));

        assertThat(userService.changeRole(userId, UserRole.USER)).isFalse();

        verify(userPort, never()).save(any());
        verify(redisBlacklistAdapter, never()).markClaimsChanged(any(), any());
    }

    @Test
    @DisplayName("승인되지 않은(PENDING·REJECTED) 사용자는 역할을 바꿀 수 없다")
    void changeRole_promoteNonActive_throws() {
        UUID pendingId = UUID.randomUUID(), rejectedId = UUID.randomUUID();
        when(userPort.findByIdOrThrow(pendingId)).thenReturn(pendingUser(pendingId));
        when(userPort.findByIdOrThrow(rejectedId)).thenReturn(rejectedUser(rejectedId));

        assertThatThrownBy(() -> userService.changeRole(pendingId, UserRole.ADMIN))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("승인된 사용자만");
        assertThatThrownBy(() -> userService.changeRole(rejectedId, UserRole.ADMIN))
                .isInstanceOf(IllegalStateException.class);
        verify(userPort, never()).save(any());
    }

    @Test
    @DisplayName("마지막 승인 관리자는 강등할 수 없다 — 관리자 행을 잠그고 센다")
    void changeRole_demoteLastActiveAdmin_throws() {
        UUID userId = UUID.randomUUID();
        when(userPort.findByIdOrThrow(userId)).thenReturn(DomainFixtures.userWithStatus(userId, UserStatus.ACTIVE, UserRole.ADMIN));
        when(userPort.lockAndCountActiveAdmins()).thenReturn(1L);

        assertThatThrownBy(() -> userService.changeRole(userId, UserRole.USER))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("최소 1명");
        verify(userPort, never()).save(any());
    }

    @Test
    @DisplayName("승인 관리자가 둘 이상이면 강등할 수 있다")
    void changeRole_demoteAdminWhenOthersExist_saves() {
        UUID userId = UUID.randomUUID();
        when(userPort.findByIdOrThrow(userId)).thenReturn(DomainFixtures.userWithStatus(userId, UserStatus.ACTIVE, UserRole.ADMIN));
        when(userPort.lockAndCountActiveAdmins()).thenReturn(2L);
        when(userPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        assertThat(userService.changeRole(userId, UserRole.USER)).isTrue();

        verify(userPort).save(argThat(u -> u.role() == UserRole.USER));
    }

    @Test
    @DisplayName("승인되지 않은 관리자 계정도 강등할 수 없다 — 먼저 승인해야 역할을 바꾼다")
    void changeRole_demoteNonActiveAdmin_throws() {
        UUID userId = UUID.randomUUID();
        when(userPort.findByIdOrThrow(userId)).thenReturn(DomainFixtures.userWithStatus(userId, UserStatus.REJECTED, UserRole.ADMIN));

        assertThatThrownBy(() -> userService.changeRole(userId, UserRole.USER))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("승인된 사용자만");
        verify(userPort, never()).lockAndCountActiveAdmins();
        verify(userPort, never()).save(any());
    }

    @Test
    @DisplayName("승인 대기 중이 아닌 사용자는 거절할 수 없다 — 저장·이벤트 없음")
    void reject_nonPending_throws() {
        UUID userId = UUID.randomUUID();
        when(userPort.findByIdOrThrow(userId)).thenReturn(DomainFixtures.userWithStatus(userId, UserStatus.ACTIVE, UserRole.ADMIN));

        assertThatThrownBy(() -> userService.reject(userId))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("승인 대기 중");
        verify(userPort, never()).save(any());
        verify(eventPublisher, never()).publishEvent(any(Object.class));
    }

    @Test
    @DisplayName("ADMIN seed kakaoId 신규 등록 시 ACTIVE + ADMIN 역할로 생성")
    void register_adminSeed_returnsActiveAdmin() {
        // given
        UUID uid = UUID.randomUUID();
        when(bootstrapProps.isAdmin("12345")).thenReturn(true);
        when(userPort.findByKakaoId("12345")).thenReturn(Optional.empty());
        when(userPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        // when
        User result = userService.register("12345", "adminName", uid, null);

        // then
        assertThat(result.role()).isEqualTo(UserRole.ADMIN);
        assertThat(result.status()).isEqualTo(UserStatus.ACTIVE);
    }

    @Test
    @DisplayName("일반 사용자 신규 등록 시 PENDING + USER 역할로 생성")
    void register_normalUser_returnsPendingUser() {
        // given
        UUID uid = UUID.randomUUID();
        when(bootstrapProps.isAdmin("99999")).thenReturn(false);
        when(userPort.findByKakaoId("99999")).thenReturn(Optional.empty());
        when(userPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        // when
        User result = userService.register("99999", "userName", uid, null);

        // then
        assertThat(result.role()).isEqualTo(UserRole.USER);
        assertThat(result.status()).isEqualTo(UserStatus.PENDING);
    }

    @Test
    @DisplayName("회원 탈퇴 시 userPort.delete 호출")
    void deleteMe_removesUser() {
        UUID id = UUID.randomUUID();
        when(userPort.findByIdOrThrow(id)).thenReturn(pendingUser(id));

        userService.deleteMe(id);

        verify(userCascadeDeleter).deleteCascade(id);
    }

    @Test
    @DisplayName("마지막 승인 관리자는 탈퇴할 수 없다")
    void deleteMe_lastActiveAdmin_throws() {
        UUID id = UUID.randomUUID();
        when(userPort.findByIdOrThrow(id)).thenReturn(DomainFixtures.userWithStatus(id, UserStatus.ACTIVE, UserRole.ADMIN));
        when(userPort.lockAndCountActiveAdmins()).thenReturn(1L);

        assertThatThrownBy(() -> userService.deleteMe(id))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("최소 1명");
        verify(userCascadeDeleter, never()).deleteCascade(any());
    }

    @Test
    @DisplayName("다른 승인 관리자가 있으면 관리자도 탈퇴할 수 있다")
    void deleteMe_adminWhenOthersExist_deletes() {
        UUID id = UUID.randomUUID();
        when(userPort.findByIdOrThrow(id)).thenReturn(DomainFixtures.userWithStatus(id, UserStatus.ACTIVE, UserRole.ADMIN));
        when(userPort.lockAndCountActiveAdmins()).thenReturn(2L);

        userService.deleteMe(id);

        verify(userCascadeDeleter).deleteCascade(id);
    }

    @Test
    @DisplayName("존재하지 않는 사용자 탈퇴 시 NoSuchElementException")
    void deleteMe_userNotFound_throws() {
        UUID id = UUID.randomUUID();
        when(userPort.findByIdOrThrow(id)).thenThrow(new NoSuchElementException("사용자를 찾을 수 없습니다: " + id));

        assertThatThrownBy(() -> userService.deleteMe(id))
                .isInstanceOf(NoSuchElementException.class);
    }

    // ─── login() 시나리오 ──────────────────────────────────────────────

    @Test
    @DisplayName("신규 사용자 login: findByKakaoId 결과 없으면 register 경로 → 새 User 반환")
    void login_newUser_registersAndReturns() {
        // given
        String code = "auth-code";
        String redirectUri = "https://example.com/callback";
        String kakaoId = "kakao-new-001";
        String accessToken = "kakao-access-token";
        UUID newUserId = UUID.randomUUID();

        when(kakaoOAuthAdapter.exchangeCodeForToken(code, redirectUri)).thenReturn(accessToken);
        when(kakaoOAuthAdapter.getUserInfo(accessToken)).thenReturn(new KakaoUserInfo(kakaoId, "신규사용자", null));
        when(bootstrapProps.isAdmin(kakaoId)).thenReturn(false);
        // register() 내부: findByKakaoId → empty → save 경로
        when(userPort.findByKakaoId(kakaoId)).thenReturn(Optional.empty());
        when(userPort.save(any())).thenAnswer(inv -> {
            User u = inv.getArgument(0);
            // UUID가 null이 아닌 User를 그대로 반환 (id는 register()에서 전달된 UUID)
            return u;
        });

        // when
        User result = userService.login(code, redirectUri);

        // then
        assertThat(result.kakaoId()).isEqualTo(kakaoId);
        assertThat(result.status()).isEqualTo(UserStatus.PENDING);
        assertThat(result.role()).isEqualTo(UserRole.USER);
        verify(userPort).save(any()); // 신규 저장 1회
        verify(userServiceProvider).getObject(); // 트랜잭션 프록시를 통해 register 호출
        verify(eventPublisher).publishEvent(any(NewUserRegisteredEvent.class));
    }

    @Test
    @DisplayName("기존 사용자 login: findByKakaoId 결과 있으면 기존 User 반환 (register 내 save 미호출)")
    void login_existingUser_returnsExistingWithoutSave() {
        // given
        String code = "auth-code";
        String redirectUri = "https://example.com/callback";
        String kakaoId = "kakao-existing-001";
        String accessToken = "kakao-access-token";
        UUID existingId = UUID.randomUUID();
        User existingUser = new User(existingId, kakaoId, "기존사용자", null, UserStatus.ACTIVE, UserRole.USER,
                null, null, null, null, NotificationChannel.TELEGRAM);

        when(kakaoOAuthAdapter.exchangeCodeForToken(code, redirectUri)).thenReturn(accessToken);
        when(kakaoOAuthAdapter.getUserInfo(accessToken)).thenReturn(new KakaoUserInfo(kakaoId, "기존사용자", null));
        when(bootstrapProps.isAdmin(kakaoId)).thenReturn(false);
        // register() 내부: findByKakaoId → 기존 사용자 반환 → orElseGet 미실행
        when(userPort.findByKakaoId(kakaoId)).thenReturn(Optional.of(existingUser));

        // when
        User result = userService.login(code, redirectUri);

        // then
        assertThat(result).isEqualTo(existingUser);
        verify(userPort, never()).save(any()); // 기존 사용자 → 저장 없음
        verify(eventPublisher, never()).publishEvent(any(Object.class)); // any()는 ApplicationEvent 오버로드로 해석돼 record 이벤트를 놓친다 // 이벤트 발행 없음
    }

    // 카카오 ID는 개인정보다 — 로그·오류 기록에 남으면 탈퇴 뒤 비식별화한 기록을 다시 사람과 이을 수 있다
    @Test
    @DisplayName("로그인이 남기는 로그 4종에 카카오 ID가 없다")
    void login_logsDoNotContainKakaoId() {
        String kakaoId = "kakao-secret-001";
        User existingUser = new User(UUID.randomUUID(), kakaoId, "기존사용자", null, UserStatus.ACTIVE, UserRole.USER,
                null, null, null, null, NotificationChannel.TELEGRAM);
        when(kakaoOAuthAdapter.exchangeCodeForToken("code", "uri")).thenReturn("token");
        when(kakaoOAuthAdapter.getUserInfo("token")).thenReturn(new KakaoUserInfo(kakaoId, "기존사용자", "user@example.com"));
        when(bootstrapProps.isAdmin(kakaoId)).thenReturn(false, false, false, true); // 가입 2회, 동시 가입 2회 뒤 seed 승격
        when(adminSeedPromoter.promote(any())).thenAnswer(inv -> inv.getArgument(0));
        when(userPort.findByKakaoId(kakaoId)).thenReturn(Optional.empty(), Optional.empty(), Optional.of(existingUser));
        when(userPort.save(any())).thenAnswer(inv -> inv.getArgument(0))
                .thenThrow(new DataIntegrityViolationException("중복"))
                .thenAnswer(inv -> inv.getArgument(0));

        List<String> logs = captureLogs(() -> {
            userService.login("code", "uri"); // 신규 가입
            userService.login("code", "uri"); // 동시 가입 → 기존 사용자 → ADMIN 승격 → 이메일 동기화
        });

        assertThat(String.join("\n", logs))
                .contains("신규 사용자 등록", "중복 가입 시도", "ADMIN promote", "이메일 동기화")
                .doesNotContain(kakaoId);
    }

    // 다른 테스트가 같은 로거에 동시에 남긴 로그가 섞일 수 있다 — 읽기 전에 떼어 목록이 더 바뀌지 않게 한다
    private static List<String> captureLogs(Runnable action) {
        Logger logger = (Logger) LoggerFactory.getLogger(UserService.class);
        ListAppender<ILoggingEvent> appender = new ListAppender<>();
        appender.start();
        logger.addAppender(appender);
        try {
            action.run();
        } finally {
            logger.detachAppender(appender);
            appender.stop();
        }
        return List.copyOf(appender.list).stream().map(ILoggingEvent::getFormattedMessage).toList();
    }

    @Test
    @DisplayName("동시 가입 뒤 사용자를 못 찾은 예외 메시지에 카카오 ID를 남기지 않는다")
    void login_userMissingAfterRace_exceptionDoesNotContainKakaoId() {
        when(kakaoOAuthAdapter.exchangeCodeForToken("code", "uri")).thenReturn("token");
        when(kakaoOAuthAdapter.getUserInfo("token")).thenReturn(new KakaoUserInfo("kakao-secret-001", "신규", null));
        when(userPort.findByKakaoId("kakao-secret-001")).thenReturn(Optional.empty());
        when(userPort.save(any())).thenThrow(new DataIntegrityViolationException("중복"));

        assertThatThrownBy(() -> userService.login("code", "uri"))
                .isInstanceOf(NoSuchElementException.class)
                .hasMessage("사용자를 찾을 수 없습니다.");
    }

    @Test
    @DisplayName("ADMIN seed promote는 login() 안에서 직접 저장하지 않고 AdminSeedPromoter(트랜잭션 경계)로 위임한다")
    void login_adminSeedPromote_delegatesToTransactionalPromoter() {
        // given: login()은 @Transactional(NOT_SUPPORTED)라 여기서 직접 save+발행하면 복제본 동기화
        // 이벤트가 트랜잭션 밖에서 나가 재시도 없이 유실될 수 있다 — 별도 빈 경유가 계약이다
        String code = "auth-code";
        String redirectUri = "https://example.com/callback";
        String kakaoId = "kakao-admin-seed";
        String accessToken = "kakao-access-token";
        UUID existingId = UUID.randomUUID();
        User plainUser = new User(existingId, kakaoId, "승격대상", null, UserStatus.PENDING, UserRole.USER,
                null, null, null, null, NotificationChannel.TELEGRAM);
        User promoted = plainUser.withStatus(UserStatus.ACTIVE).withRole(UserRole.ADMIN);

        when(kakaoOAuthAdapter.exchangeCodeForToken(code, redirectUri)).thenReturn(accessToken);
        when(kakaoOAuthAdapter.getUserInfo(accessToken)).thenReturn(new KakaoUserInfo(kakaoId, "승격대상", null));
        when(bootstrapProps.isAdmin(kakaoId)).thenReturn(true);
        when(userPort.findByKakaoId(kakaoId)).thenReturn(Optional.of(plainUser));
        when(adminSeedPromoter.promote(plainUser)).thenReturn(promoted);

        // when
        User result = userService.login(code, redirectUri);

        // then
        assertThat(result.role()).isEqualTo(UserRole.ADMIN);
        verify(adminSeedPromoter).promote(plainUser);
        verify(userPort, never()).save(any());                      // login()이 직접 저장하지 않는다
    }

    @Test
    @DisplayName("기존 사용자 login: email 미보유 + 카카오 응답에 email 있으면 백필 저장")
    void login_existingUserWithoutEmail_backfillsEmailFromKakao() {
        // given
        String code = "auth-code";
        String redirectUri = "https://example.com/callback";
        String kakaoId = "kakao-existing-002";
        String accessToken = "kakao-access-token";
        String kakaoEmail = "user@example.com";
        UUID existingId = UUID.randomUUID();
        User existingUser = new User(existingId, kakaoId, "기존사용자", null, UserStatus.ACTIVE, UserRole.USER,
                null, null, null, null, NotificationChannel.TELEGRAM);

        when(kakaoOAuthAdapter.exchangeCodeForToken(code, redirectUri)).thenReturn(accessToken);
        when(kakaoOAuthAdapter.getUserInfo(accessToken)).thenReturn(new KakaoUserInfo(kakaoId, "기존사용자", kakaoEmail));
        when(bootstrapProps.isAdmin(kakaoId)).thenReturn(false);
        when(userPort.findByKakaoId(kakaoId)).thenReturn(Optional.of(existingUser));
        when(userPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        // when
        User result = userService.login(code, redirectUri);

        // then
        assertThat(result.email()).isEqualTo(kakaoEmail);
        verify(userPort).save(argThat(u -> kakaoEmail.equals(u.email())));
    }

    @Test
    @DisplayName("기존 사용자 login: 카카오 이메일이 기존과 다르면 최신값으로 갱신")
    void login_existingUserWithDifferentEmail_updatesToLatest() {
        // given
        String code = "auth-code";
        String redirectUri = "https://example.com/callback";
        String kakaoId = "kakao-existing-003";
        String accessToken = "kakao-access-token";
        UUID existingId = UUID.randomUUID();
        User existingUser = new User(existingId, kakaoId, "기존사용자", "old@example.com", UserStatus.ACTIVE, UserRole.USER,
                null, null, null, null, NotificationChannel.TELEGRAM);

        when(kakaoOAuthAdapter.exchangeCodeForToken(code, redirectUri)).thenReturn(accessToken);
        when(kakaoOAuthAdapter.getUserInfo(accessToken)).thenReturn(new KakaoUserInfo(kakaoId, "기존사용자", "new@example.com"));
        when(bootstrapProps.isAdmin(kakaoId)).thenReturn(false);
        when(userPort.findByKakaoId(kakaoId)).thenReturn(Optional.of(existingUser));
        when(userPort.save(any())).thenAnswer(inv -> inv.getArgument(0));

        // when
        User result = userService.login(code, redirectUri);

        // then
        assertThat(result.email()).isEqualTo("new@example.com");
        verify(userPort).save(argThat(u -> "new@example.com".equals(u.email())));
    }

    @Test
    @DisplayName("기존 사용자 login: 카카오 이메일이 기존과 동일하면 저장 없음")
    void login_existingUserWithSameEmail_doesNotSave() {
        // given
        String code = "auth-code";
        String redirectUri = "https://example.com/callback";
        String kakaoId = "kakao-existing-004";
        String accessToken = "kakao-access-token";
        UUID existingId = UUID.randomUUID();
        User existingUser = new User(existingId, kakaoId, "기존사용자", "same@example.com", UserStatus.ACTIVE, UserRole.USER,
                null, null, null, null, NotificationChannel.TELEGRAM);

        when(kakaoOAuthAdapter.exchangeCodeForToken(code, redirectUri)).thenReturn(accessToken);
        when(kakaoOAuthAdapter.getUserInfo(accessToken)).thenReturn(new KakaoUserInfo(kakaoId, "기존사용자", "same@example.com"));
        when(bootstrapProps.isAdmin(kakaoId)).thenReturn(false);
        when(userPort.findByKakaoId(kakaoId)).thenReturn(Optional.of(existingUser));

        // when
        User result = userService.login(code, redirectUri);

        // then
        assertThat(result.email()).isEqualTo("same@example.com");
        verify(userPort, never()).save(any());
    }

    @Test
    @DisplayName("중복 등록 경쟁 조건: save에서 DataIntegrityViolationException → findByKakaoId 재조회로 fallback")
    void login_duplicateRegistration_fallbacksToExistingUser() {
        // given
        String code = "auth-code";
        String redirectUri = "https://example.com/callback";
        String kakaoId = "kakao-race-001";
        String accessToken = "kakao-access-token";
        UUID existingId = UUID.randomUUID();
        User existingUser = new User(existingId, kakaoId, "경쟁사용자", null, UserStatus.PENDING, UserRole.USER,
                null, null, null, null, NotificationChannel.TELEGRAM);

        when(kakaoOAuthAdapter.exchangeCodeForToken(code, redirectUri)).thenReturn(accessToken);
        when(kakaoOAuthAdapter.getUserInfo(accessToken)).thenReturn(new KakaoUserInfo(kakaoId, "경쟁사용자", null));
        when(bootstrapProps.isAdmin(kakaoId)).thenReturn(false);
        // register() 내부: findByKakaoId → empty → save → DataIntegrityViolationException
        when(userPort.findByKakaoId(kakaoId))
                .thenReturn(Optional.empty())             // register() 내 첫 조회: empty
                .thenReturn(Optional.of(existingUser));  // catch 블록의 fallback 재조회
        when(userPort.save(any())).thenThrow(new DataIntegrityViolationException("UK constraint"));

        // when
        User result = userService.login(code, redirectUri);

        // then
        assertThat(result).isEqualTo(existingUser);
        verify(userPort, times(2)).findByKakaoId(kakaoId); // 1차(register내) + 2차(catch fallback)
    }
}
