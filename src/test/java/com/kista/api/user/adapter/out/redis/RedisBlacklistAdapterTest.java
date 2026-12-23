package com.kista.api.user.adapter.out.redis;

import com.kista.shared.support.FixedClockTestConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class RedisBlacklistAdapterTest {

    @Mock StringRedisTemplate redisTemplate;
    @Mock ValueOperations<String, String> valueOps;
    RedisBlacklistAdapter adapter;

    @BeforeEach
    void setUp() {
        adapter = new RedisBlacklistAdapter(redisTemplate, FixedClockTestConfig.FIXED);
    }

    @Test
    void markClaimsChanged_동기화_비활성이면_즉시_기록() {
        UUID userId = UUID.randomUUID();
        given(redisTemplate.opsForValue()).willReturn(valueOps);

        adapter.markClaimsChanged(userId, Duration.ofDays(1));

        verify(valueOps).set("blacklist:rolechange:" + userId,
                String.valueOf(FixedClockTestConfig.FIXED.instant().getEpochSecond()), Duration.ofDays(1));
    }

    @Test
    void markClaimsChanged_동기화_활성이면_커밋_전에_기록하고_afterCommit에서_덮어쓴다() {
        UUID userId = UUID.randomUUID();
        String key = "blacklist:rolechange:" + userId;
        String stamp = String.valueOf(FixedClockTestConfig.FIXED.instant().getEpochSecond());
        given(redisTemplate.opsForValue()).willReturn(valueOps);
        TransactionSynchronizationManager.initSynchronization();
        try {
            adapter.markClaimsChanged(userId, Duration.ofDays(1));
            verify(valueOps, times(1)).set(key, stamp, Duration.ofDays(1)); // 커밋 전 기록(fail closed)

            TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);

            verify(valueOps, times(2)).set(key, stamp, Duration.ofDays(1)); // 커밋 뒤 덮어쓰기
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    // 이미 커밋된 요청이다 — 덮어쓰기 실패를 내보내면 성공한 승인·탈퇴가 500으로 보인다. 커밋 전 기록은 남아 있다
    @Test
    void markClaimsChanged_afterCommit_덮어쓰기_실패는_전파하지_않는다() {
        given(redisTemplate.opsForValue()).willReturn(valueOps).willThrow(new QueryTimeoutException("redis"));
        TransactionSynchronizationManager.initSynchronization();
        try {
            adapter.markClaimsChanged(UUID.randomUUID(), Duration.ofDays(1));

            assertThatCode(() -> TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit))
                    .doesNotThrowAnyException();
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void add_setsKeyWithTtl() {
        UUID userId = UUID.randomUUID();
        given(redisTemplate.opsForValue()).willReturn(valueOps);

        adapter.add(userId, Duration.ofMinutes(15));

        verify(valueOps).set("blacklist:user:" + userId, "1", Duration.ofMinutes(15));
    }

    @Test
    void isBlacklisted_keyExists_returnsTrue() {
        UUID userId = UUID.randomUUID();
        given(redisTemplate.hasKey("blacklist:user:" + userId)).willReturn(true);

        assertThat(adapter.isBlacklisted(userId)).isTrue();
    }

    @Test
    void isBlacklisted_keyAbsent_returnsFalse() {
        UUID userId = UUID.randomUUID();
        given(redisTemplate.hasKey("blacklist:user:" + userId)).willReturn(false);

        assertThat(adapter.isBlacklisted(userId)).isFalse();
    }

    @Test
    void isBlacklisted_nullFromRedis_returnsFalse() {
        UUID userId = UUID.randomUUID();
        given(redisTemplate.hasKey("blacklist:user:" + userId)).willReturn(null);

        assertThat(adapter.isBlacklisted(userId)).isFalse();
    }

    @Test
    void addJti_setsKeyWithTtl() {
        String jti = "test-jti-value";
        given(redisTemplate.opsForValue()).willReturn(valueOps);

        adapter.addJti(jti, Duration.ofDays(1));

        verify(valueOps).set("blacklist:jti:" + jti, "1", Duration.ofDays(1));
    }

    @Test
    void isJtiBlacklisted_keyExists_returnsTrue() {
        String jti = "test-jti-value";
        given(redisTemplate.hasKey("blacklist:jti:" + jti)).willReturn(true);

        assertThat(adapter.isJtiBlacklisted(jti)).isTrue();
    }

    @Test
    void isJtiBlacklisted_keyAbsent_returnsFalse() {
        String jti = "test-jti-value";
        given(redisTemplate.hasKey("blacklist:jti:" + jti)).willReturn(false);

        assertThat(adapter.isJtiBlacklisted(jti)).isFalse();
    }

    @Test
    void isJtiBlacklisted_nullFromRedis_returnsFalse() {
        String jti = "test-jti-value";
        given(redisTemplate.hasKey("blacklist:jti:" + jti)).willReturn(null);

        assertThat(adapter.isJtiBlacklisted(jti)).isFalse();
    }
}
