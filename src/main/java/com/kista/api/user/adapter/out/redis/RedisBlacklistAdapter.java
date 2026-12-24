package com.kista.api.user.adapter.out.redis;

import com.kista.shared.platform.security.RedisTokenBlacklistReader;
import com.kista.api.user.application.port.output.BlacklistPort;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

// 읽기 3종은 platform 공용 베이스(RedisTokenBlacklistReader)가 담당 — 이 어댑터는 쓰기 3종만 추가한다
@Slf4j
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
        // 커밋 전에 먼저 기록 — Redis 실패면 트랜잭션이 롤백돼 무효화 없이 상태만 바뀌는 일이 없다(fail closed)
        writeClaimsChanged(userId, ttl);
        // 커밋 뒤 시각으로 덮어써 커밋 전 옛 상태로 발급된 AT도 iat 비교에 걸리게 한다(실패해도 커밋 전 기록이 남는다)
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        writeClaimsChanged(userId, ttl);
                    } catch (DataAccessException e) { // 이미 커밋됐다 — 내보내면 성공한 요청이 500이 된다
                        log.error("[userId={}] 커밋 뒤 AT 무효화 시각 덮어쓰기 실패", userId, e);
                    }
                }
            });
        }
    }

    private void writeClaimsChanged(UUID userId, Duration ttl) {
        redisTemplate.opsForValue().set(KEY_PREFIX_CLAIMS + userId, String.valueOf(Instant.now(clock).getEpochSecond()), ttl);
    }
}
