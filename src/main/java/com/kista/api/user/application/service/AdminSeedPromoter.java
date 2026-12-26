package com.kista.api.user.application.service;

import com.kista.api.user.adapter.out.redis.RedisBlacklistAdapter;
import com.kista.api.user.domain.model.UserRole;
import com.kista.api.user.domain.model.UserStatus;
import com.kista.api.user.application.event.UserSeedPromotedEvent;
import com.kista.api.user.application.port.output.AdminNotificationSettingsPort;
import com.kista.api.user.application.port.output.UserPort;
import com.kista.api.user.domain.auth.TokenConstants;
import com.kista.api.user.domain.model.User;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

// ADMIN seed idempotent promote 전용 트랜잭션 경계.
// UserService.login()이 @Transactional(NOT_SUPPORTED)이라 그 안에서 직접 저장·발행하면 앰비언트 트랜잭션 없이 이벤트가 발행된다.
// 별도 빈으로 분리해 REQUIRED 트랜잭션을 열면 register()와 동일하게 AFTER_COMMIT + EPR 재시도가 적용된다.
@Component
@RequiredArgsConstructor
class AdminSeedPromoter {

    private final UserPort userPort;
    private final AdminNotificationSettingsPort adminNotificationSettingsPort; // 승격 시 남은 관리자 알림 설정 삭제
    private final ApplicationEventPublisher eventPublisher; // 승격 감사 로그 이벤트 — admin이 커밋 후 기록
    private final RedisBlacklistAdapter redisBlacklistAdapter; // 상태·역할 변경 시 옛 AT 무효화

    @Transactional
    User promote(User user) {
        User promoted = userPort.save(user.withStatus(UserStatus.ACTIVE).withRole(UserRole.ADMIN));
        adminNotificationSettingsPort.deleteByUserId(promoted.id()); // UserService.changeRole과 같이 기본값에서 시작한다
        // 표시 → (호출자가) 발급 순서 유지 — 같은 초에 발급된 AT는 isBefore가 false라 통과한다
        redisBlacklistAdapter.markClaimsChanged(promoted.id(), TokenConstants.REVOCATION_TTL);
        eventPublisher.publishEvent(new UserSeedPromotedEvent(promoted.id()));
        return promoted;
    }
}
