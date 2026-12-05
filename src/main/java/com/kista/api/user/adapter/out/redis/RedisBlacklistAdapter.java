package com.kista.api.user.adapter.out.redis;

import com.kista.shared.platform.security.RedisTokenBlacklistReader;
import com.kista.api.user.application.port.output.BlacklistPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

// 읽기 3종은 platform 공용 베이스(RedisTokenBlacklistReader)가 담당 — 이 어댑터는 쓰기 3종만 추가한다
@Component
class RedisBlacklistAdapter extends RedisTokenBlacklistReader implements BlacklistPort {

    private final Clock clock; // 변경 시각 기준 — 커밋 뒤 시각을 찍는다

    RedisBlacklistAdapter(StringRedisTemplate redisTemplate, Clock clock) {
        super(redisTemplate);
        this.clock = clock;
    }

    @Override
    public void add(UUID userId, Duration ttl) {
        redisTemplate.opsForValue().set(KEY_PREFIX + userId, "1", ttl);
    }

    @Override
    public void addJti(String jti, Duration ttl) {
        redisTemplate.opsForValue().set(KEY_PREFIX_JTI + jti, "1", ttl);
    }

    @Override
    public void markClaimsChanged(UUID userId, Duration ttl) {
        // 커밋 뒤 시각으로 찍어야 커밋 전 옛 상태로 발급된 AT가 iat 비교에 걸린다(롤백 시 기록 없음)
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    writeClaimsChanged(userId, ttl);
                }
            });
        } else {
            writeClaimsChanged(userId, ttl);
        }
    }

    private void writeClaimsChanged(UUID userId, Duration ttl) {
        redisTemplate.opsForValue().set(KEY_PREFIX_CLAIMS + userId, String.valueOf(Instant.now(clock).getEpochSecond()), ttl);
    }
}
