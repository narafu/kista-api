package com.kista.tradingcore.notify.adapter.out.gateway;

import com.kista.shared.kernel.StrategyCycleSeedType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.trading.application.event.CycleCompletedEvent;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.trading.domain.model.TradingUserProfile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;

// fallbackExecution 알림 리스너가 트랜잭션 밖 발행 지점(CyclePositionPersistor 등)에서 인라인 실행될 때
// 알림 경로 실패(FCM 위임 XADD)가 발행자에게 전파되지 않는지 실 컨텍스트로 잠근다
@Tag("integration")
// DB 15 — 로컬 실행 중인 앱(DB 0)의 Redis 스트림과 섞이지 않도록 테스트 전용 DB
@SpringBootTest(properties = "spring.data.redis.url=redis://localhost:6379/15")
// XADD 실패를 주입한 spy 컨텍스트 — 캐시로 남아 다른 테스트에 재사용되지 않게 폐기한다
@DirtiesContext
@ActiveProfiles("test")
@Execution(ExecutionMode.SAME_THREAD) // 실 DB
class FallbackListenerPropagationIT {

    @Autowired ApplicationEventPublisher eventPublisher;
    @Autowired JdbcTemplate jdbcTemplate;
    @MockitoSpyBean StringRedisTemplate redisTemplate; // XADD 실패 주입용
    @MockitoBean TradingUserProfilePort userProfilePort; // root 구현(api.user)이 trading-core 테스트 컨텍스트에 없어 대체

    private final UUID userId = UUID.randomUUID();

    @AfterEach
    void tearDown() {
        jdbcTemplate.update("DELETE FROM event_publication WHERE serialized_event LIKE ?", "%" + userId + "%");
    }

    @Test
    void 트랜잭션_밖_사이클_종료_알림_실패가_발행자로_전파되지_않는다() {
        // 텔레그램 미연결 프로필 — 알림은 FCM 위임(Redis XADD)만 탄다
        when(userProfilePort.findByUserId(userId)).thenReturn(Optional.of(new TradingUserProfile(userId, Map.of(), null, null)));
        doThrow(new RedisConnectionFailureException("redis down")).when(redisTemplate).opsForStream();

        assertThatCode(() -> eventPublisher.publishEvent(new CycleCompletedEvent(userId, UUID.randomUUID(), "IT",
                StrategyType.INFINITE, StrategyTicker.SOXL, StrategyCycleSeedType.NONE)))
                .doesNotThrowAnyException();
    }
}
