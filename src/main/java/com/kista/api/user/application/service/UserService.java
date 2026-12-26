package com.kista.api.user.application.service;

import com.kista.api.user.adapter.out.kakao.KakaoOAuthAdapter;
import com.kista.api.user.adapter.out.redis.RedisBlacklistAdapter;
import com.kista.api.user.config.AdminBootstrapProperties;
import com.kista.api.user.config.TermsProperties;
import com.kista.api.user.application.event.NewUserRegisteredEvent;
import com.kista.api.user.application.event.UserApprovedEvent;
import com.kista.api.user.application.event.UserRejectedEvent;
import com.kista.api.user.application.event.UserReappliedEvent;
import com.kista.api.user.domain.auth.TokenConstants;
import com.kista.api.user.domain.model.KakaoUserInfo;
import com.kista.api.user.domain.model.User;
import com.kista.api.user.application.port.output.*;
import com.kista.shared.platform.persistence.UuidV7;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.modulith.NamedInterface;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import org.jspecify.annotations.Nullable;

import java.time.Clock;
import java.time.Instant;
import java.util.NoSuchElementException;
import java.util.UUID;
import com.kista.api.user.domain.model.UserRole;
import com.kista.api.user.domain.model.UserStatus;

@Slf4j
@Service
@RequiredArgsConstructor
@Transactional
@NamedInterface("api")
public class UserService {

    private final UserPort userPort;
    private final UserCascadeDeleter userCascadeDeleter;
    private final AdminNotificationSettingsPort adminNotificationSettingsPort; // 강등 시 관리자 알림 설정 삭제
    private final ApplicationEventPublisher eventPublisher; // 트랜잭션 커밋 후 이벤트 발행용
    private final AdminBootstrapProperties bootstrapProps; // ADMIN seed 목록
    private final KakaoOAuthAdapter kakaoOAuthAdapter; // 카카오 OAuth 토큰 교환 + 사용자 정보 조회
    private final RedisBlacklistAdapter redisBlacklistAdapter; // 상태·역할 변경 시 옛 AT 무효화
    private final ApprovalPolicyPort approvalPolicyPort; // 승인설정 조회 (admin RuntimeSettingsService가 구현, 포트 역전)
    private final ObjectProvider<UserService> userServiceProvider; // OAuth 이후 트랜잭션 프록시 재진입
    private final AdminSeedPromoter adminSeedPromoter; // ADMIN seed promote 트랜잭션 경계 (login()이 NOT_SUPPORTED라 분리)
    private final TermsProperties terms; // 약관 시행 여부 — 시행 중이면 신규는 동의 뒤에 가입 신청이 끝난다
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    @Transactional(readOnly = true)
    public User getById(UUID id) {
        return userPort.findByIdOrThrow(id);
    }

    // /me 응답용 재신청 가능 시각 — 쿨다운이 걸려 있으면 해제 시각, 아니면 null
    @Transactional(readOnly = true)
    public @Nullable Instant reapplyAvailableAt(User user) {
        // PENDING만 승인 설정에 좌우된다 — 그 외 상태는 설정 조회(DB) 없이 판정
        if (user.status() != UserStatus.PENDING && user.status() != UserStatus.REJECTED) return null;
        boolean approvalRequired = user.status() != UserStatus.PENDING || approvalPolicyPort.approvalRequired();
        return user.reapplyAvailableAt(approvalRequired, Instant.now(clock));
    }

    @Transactional(propagation = Propagation.NOT_SUPPORTED) // OAuth HTTP 호출 + 신규 사용자 저장 — 트랜잭션 불필요 (단건 저장은 JPA auto-commit)
    public User login(String code, String redirectUri) {
        // 인가 코드를 카카오 액세스 토큰으로 교환
        String kakaoAccessToken = kakaoOAuthAdapter.exchangeCodeForToken(code, redirectUri);
        // 카카오 액세스 토큰으로 사용자 정보 조회
        KakaoUserInfo kakaoUser = kakaoOAuthAdapter.getUserInfo(kakaoAccessToken);

        User user;
        try {
            // 신규 사용자 등록 시도 (기존 사용자면 그대로 반환)
            // 외부 OAuth 호출이 끝난 뒤 프록시를 통해 가입 트랜잭션만 시작한다.
            user = userServiceProvider.getObject()
                    .register(kakaoUser.kakaoId(), kakaoUser.nickname(), UuidV7.next());
        } catch (DataIntegrityViolationException _) {
            // 동시 가입 경쟁 조건 → 기존 사용자 직접 조회 (self-invocation 방지)
            log.debug("중복 가입 시도 → 기존 사용자 반환"); // 카카오 ID는 개인정보라 로그·예외 메시지에 남기지 않는다
            user = userPort.findByKakaoId(kakaoUser.kakaoId())
                    .orElseThrow(() -> new NoSuchElementException("사용자를 찾을 수 없습니다."));
        }
        // ADMIN seed인데 아직 USER이면 idempotent promote (seed 목록 사후 추가 케이스 포함)
        // register()와 같은 이유로 별도 빈 경유 — 이 메서드는 NOT_SUPPORTED라 여기서 직접 저장하면
        // 이벤트가 트랜잭션 밖에서 발행돼 재시도 없이 유실될 수 있다(AdminSeedPromoter 주석 참고)
        if (bootstrapProps.isAdmin(user.kakaoId()) && user.role() != UserRole.ADMIN) {
            log.info("[userId={}] 기존 사용자 ADMIN promote", user.id());
            user = adminSeedPromoter.promote(user);
        }
        return user;
    }

    public User register(String kakaoId, String nickname, UUID userId) {
        // 기존 사용자면 반환, 신규이면 역할/상태 결정 후 저장 + 관리자 알림
        return userPort.findByKakaoId(kakaoId).orElseGet(() -> {
            // ADMIN seed 여부에 따라 역할/상태 결정
            boolean isAdminSeed = bootstrapProps.isAdmin(kakaoId);
            UserRole role = isAdminSeed ? UserRole.ADMIN : UserRole.USER;
            Instant now = Instant.now(clock);
            // 약관 시행 중이면 동의 전 상태로만 저장한다 — 상태 결정과 관리자 알림은 동의할 때(ConsentService.agree) 한다
            if (terms.currentVersion(now) != null) {
                User pending = userPort.save(new User(userId, kakaoId, nickname, isAdminSeed ? UserStatus.ACTIVE : UserStatus.PENDING, role,
                        null, null, null, null, User.DEFAULT_CHANNEL, now));
                log.info("[userId={}] 신규 사용자 등록 — 약관 동의 전", userId);
                return pending;
            }
            // 관리자는 항상 활성화하고 일반 사용자는 현재 승인 설정에 따라 초기 상태를 결정한다.
            // 잠금 조회 필수 — 관리자의 승인설정 OFF 전환(RuntimeSettingsService.update)과 같은 행을
            // 잠가 직렬화해야, 전환 중 INSERT된 PENDING 사용자가 전환 시점의 일괄 활성화에서 누락되지 않는다
            // (RuntimeSettingsApprovalConcurrencyIT로 검증됨). 처리량보다 "PENDING 누락 없음" 보장이 우선.
            boolean approvalRequired = approvalPolicyPort.approvalRequiredForUpdate();
            UserStatus status = isAdminSeed || !approvalRequired
                    ? UserStatus.ACTIVE
                    : UserStatus.PENDING;
            User newUser = new User(userId, kakaoId, nickname, status, role,
                    null, null, null, null, User.DEFAULT_CHANNEL, null);
            User saved = userPort.save(newUser);
            log.info("[userId={}] 신규 사용자 등록", userId);
            // 트랜잭션 커밋 성공 후에만 알림 발송 (race condition 시 롤백된 트랜잭션은 알림 미발송)
            eventPublisher.publishEvent(new NewUserRegisteredEvent(saved.id()));
            return saved;
        });
    }

    public void approve(UUID userId) {
        // PENDING·REJECTED → ACTIVE, 이미 ACTIVE면 409 (중복 승인 차단)
        User updated = userPort.findByIdOrThrow(userId).approve();
        userPort.save(updated);
        redisBlacklistAdapter.markClaimsChanged(userId, TokenConstants.REVOCATION_TTL); // 상태 변경 — 옛 AT 무효화
        log.info("[userId={}] 사용자 승인", userId);
        // 커밋 성공 후 알림 — 롤백 시 알림 미발송
        eventPublisher.publishEvent(new UserApprovedEvent(updated.id()));
    }

    public void reject(UUID userId) {
        User user = userPort.findByIdOrThrow(userId);
        // PENDING만 REJECTED 전환 + 24h 카운트다운 시작 (lastReappliedAt = now) — 승인된 사용자·관리자는 400
        User updated = user.reject(Instant.now(clock));
        userPort.save(updated);
        log.info("[userId={}] 사용자 거절", userId);
        // 커밋 성공 후 알림 — 롤백 시 알림 미발송
        eventPublisher.publishEvent(new UserRejectedEvent(updated.id()));
        // 세션은 유지 — 옛 AT만 무효화하고 refresh로 REJECTED AT를 받아 /rejected 화면·재신청을 쓰게 한다
        redisBlacklistAdapter.markClaimsChanged(userId, TokenConstants.REVOCATION_TTL);
    }

    public void reapply(UUID userId) {
        User user = userPort.findByIdOrThrow(userId);
        Instant now = Instant.now(clock);
        // register()와 동일한 이유로 잠금 조회 필수 — 관리자의 승인설정 전환과 직렬화한다.
        boolean approvalRequired = approvalPolicyPort.approvalRequiredForUpdate();

        user.requireSignupComplete();
        // PENDING·REJECTED만 재신청 가능, 쿨다운 판정은 도메인 User 한 곳
        if (user.status() != UserStatus.PENDING && user.status() != UserStatus.REJECTED)
            throw new IllegalStateException("현재 상태에서는 재신청할 수 없습니다.");
        user.requireReapplyAllowed(approvalRequired, now);

        // 승인 설정에 맞는 상태로 전환하고 기존 재신청 시각과 이벤트 흐름을 보존한다.
        UserStatus status = approvalRequired ? UserStatus.PENDING : UserStatus.ACTIVE;
        User updated = user.withStatus(status, now);
        userPort.save(updated);
        redisBlacklistAdapter.markClaimsChanged(userId, TokenConstants.REVOCATION_TTL); // 상태 변경 — 옛 AT 무효화
        log.info("[userId={}] 사용자 재신청", userId);
        // 결과 상태에 맞춰 관리자 승인 요청 또는 사용자 승인 알림을 한 번만 발행한다.
        if (approvalRequired) {
            eventPublisher.publishEvent(new UserReappliedEvent(updated.id()));
        } else {
            eventPublisher.publishEvent(new UserApprovedEvent(updated.id()));
        }
    }

    // 역할 저장 + 기존 AT 무효화. 바뀌었으면 true, 이미 그 역할이면 아무것도 하지 않고 false.
    // 역할은 승인된(ACTIVE) 사용자만 바꾼다(관리자 화면과 같은 기준), 마지막 관리자는 강등하지 않는다(자기 강등 검증은 호출자 정책)
    public boolean changeRole(UUID userId, UserRole role) {
        User user = userPort.findByIdOrThrow(userId);
        if (user.role() == role) return false;
        if (user.status() != UserStatus.ACTIVE) {
            throw new IllegalStateException("승인된 사용자만 역할을 바꿀 수 있습니다.");
        }
        requireAnotherAdmin(user);
        // 1단계: 역할 저장
        userPort.save(user.withRole(role));
        // 관리자에서 내려가면 알림 설정을 지운다 — 다시 관리자가 되면 옛 봇이 아니라 기본값에서 시작한다
        if (role != UserRole.ADMIN) adminNotificationSettingsPort.deleteByUserId(userId);
        // 2단계: 기존 AT 무효화 — 변경 시각 이전 발급 토큰은 JwtAuthFilter가 401 처리 (refresh로 새 role AT 발급)
        redisBlacklistAdapter.markClaimsChanged(userId, TokenConstants.REVOCATION_TTL);
        return true;
    }

    // 탈퇴·관리자 삭제 공통 — 마지막 관리자는 지우지 않는다
    public void deleteMe(UUID userId) {
        requireAnotherAdmin(userPort.findByIdOrThrow(userId));
        userCascadeDeleter.deleteCascade(userId);
        log.info("[userId={}] 사용자 탈퇴", userId);
    }

    // 대상이 승인된 관리자면, 대상을 빼고도 승인된 관리자가 남아야 한다 — 관리자 행 잠금으로 동시 강등·삭제를 직렬화한다
    private void requireAnotherAdmin(User user) {
        if (user.role() == UserRole.ADMIN && user.status() == UserStatus.ACTIVE && !user.signupPending()
                && userPort.lockAndCountActiveAdmins() <= 1) {
            throw new IllegalStateException("최소 1명의 관리자가 존재해야 합니다.");
        }
    }
}
