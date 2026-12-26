package com.kista.api.user.application.service;

import com.kista.shared.kernel.UserDeletedEvent;
import com.kista.api.user.application.event.UserSessionsEndedEvent;
import com.kista.api.user.adapter.out.redis.RedisBlacklistAdapter;
import com.kista.api.user.adapter.out.persistence.auth.RefreshTokenStore;
import com.kista.api.user.application.port.output.AdminNotificationSettingsPort;
import com.kista.api.user.application.port.output.UserPort;
import com.kista.api.user.application.port.output.UserSettingsPort;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.time.Duration;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
@DisplayName("UserCascadeDeleter 단위 테스트")
class UserCascadeDeleterTest {

    @Mock UserPort userPort;
    @Mock UserSettingsPort userSettingsPort;
    @Mock AdminNotificationSettingsPort adminNotificationSettingsPort;
    @Mock RefreshTokenStore refreshTokenStore;
    @Mock RedisBlacklistAdapter redisBlacklistAdapter;
    @Mock ApplicationEventPublisher eventPublisher;

    @InjectMocks UserCascadeDeleter deleter;

    @Test
    @DisplayName("자기 소유 데이터만 직접 정리하고, 계좌를 포함한 모든 cascade는 UserDeletedEvent로 위임한다")
    void deleteCascade_softDeletesAndPublishesEvent() {
        UUID userId = UUID.randomUUID();

        deleter.deleteCascade(userId);

        verify(userPort).delete(userId);
        verify(userSettingsPort).deleteByUserId(userId);
        verify(adminNotificationSettingsPort).deleteByUserId(userId);
        verify(refreshTokenStore).deleteAllByUserId(userId);
        verify(redisBlacklistAdapter).add(eq(userId), any(Duration.class));
        verify(eventPublisher).publishEvent(new UserDeletedEvent(userId));
        verify(eventPublisher).publishEvent(new UserSessionsEndedEvent(userId)); // 열린 체결 스트림 닫기
    }
}
