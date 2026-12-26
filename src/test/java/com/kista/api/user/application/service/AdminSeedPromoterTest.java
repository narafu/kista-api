package com.kista.api.user.application.service;

import com.kista.api.user.adapter.out.redis.RedisBlacklistAdapter;
import com.kista.api.user.application.event.UserSeedPromotedEvent;
import org.springframework.context.ApplicationEventPublisher;
import com.kista.api.user.domain.model.UserRole;
import com.kista.api.user.domain.model.UserStatus;
import com.kista.api.support.DomainFixtures;
import com.kista.api.user.application.port.output.AdminNotificationSettingsPort;
import com.kista.api.user.application.port.output.UserPort;
import com.kista.api.user.domain.auth.TokenConstants;
import com.kista.api.user.domain.model.User;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("AdminSeedPromoter 단위 테스트")
class AdminSeedPromoterTest {

    @Mock UserPort userPort;
    @Mock AdminNotificationSettingsPort adminNotificationSettingsPort;
    @Mock ApplicationEventPublisher eventPublisher;
    @Mock RedisBlacklistAdapter redisBlacklistAdapter;

    @InjectMocks AdminSeedPromoter promoter;

    @Test
    @DisplayName("ACTIVE+ADMIN으로 저장하고 승격 이벤트를 발행한다")
    void promote_savesActiveAdminAndPublishesEvent() {
        UUID userId = UUID.randomUUID();
        User plain = DomainFixtures.userWithStatus(userId, UserStatus.PENDING, (Instant) null);
        when(userPort.save(any(User.class))).thenAnswer(inv -> inv.getArgument(0));

        User result = promoter.promote(plain);

        assertThat(result.status()).isEqualTo(UserStatus.ACTIVE);
        assertThat(result.role()).isEqualTo(UserRole.ADMIN);

        // 설정을 모르는 이전 이미지에서 강등됐으면 옛 봇이 남아 있다
        verify(adminNotificationSettingsPort).deleteByUserId(userId);
        // 상태·역할 변경 시각 기록 — 이전 AT 무효화
        verify(redisBlacklistAdapter).markClaimsChanged(userId, TokenConstants.REVOCATION_TTL);
        // 감사 로그용 승격 이벤트 발행
        verify(eventPublisher).publishEvent(new UserSeedPromotedEvent(userId));
    }
}
