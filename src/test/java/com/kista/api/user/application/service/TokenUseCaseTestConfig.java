package com.kista.api.user.application.service;

import com.kista.api.user.adapter.out.persistence.auth.RefreshTokenStore;
import com.kista.api.user.adapter.out.redis.RedisBlacklistAdapter;
import com.kista.shared.support.FixedClockTestConfig;
import java.time.Clock;
import com.kista.api.user.application.port.output.UserPort;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;

// TokenServiceRotationRollbackIT(adapter 패키지) 전용 — TokenService(package-private)를 빈으로 노출
@TestConfiguration
public class TokenUseCaseTestConfig {

    @Bean
    public RefreshTokenSuccessorDeriver refreshTokenSuccessorDeriver(@Value("${crypto.aes-key}") String aesKey) {
        return new RefreshTokenSuccessorDeriver(aesKey);
    }

    @Bean
    public TokenService tokenService(RefreshTokenStore refreshTokenStore, RedisBlacklistAdapter redisBlacklistAdapter, UserPort userPort, Clock clock,
                                    RefreshTokenSuccessorDeriver deriver, ApplicationEventPublisher eventPublisher) {
        return new TokenService(refreshTokenStore, redisBlacklistAdapter, userPort, Mockito.mock(ConsentService.class), clock, deriver, eventPublisher);
    }
}
