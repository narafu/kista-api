package com.kista.api.user.adapter.out.persistence.auth;

import com.kista.api.user.domain.auth.RefreshToken;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

@Component
@RequiredArgsConstructor
public class RefreshTokenStore {

    private final RefreshTokenJpaRepository repository;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    @Transactional
    public void save(RefreshToken token) {
        repository.save(RefreshTokenEntity.from(token));
    }

    @Transactional(readOnly = true)
    public Optional<RefreshToken> findByTokenHash(String tokenHash) {
        return repository.findByTokenHash(tokenHash).map(RefreshTokenEntity::toDomain);
    }

    @Transactional
    public void deleteByTokenHash(String tokenHash) {
        repository.deleteByTokenHash(tokenHash);
    }

    // 탈퇴 / 기기 전체 로그아웃 시 세션 폐기
    @Transactional
    public void deleteAllByUserId(UUID userId) {
        repository.deleteAllByUserId(userId);
    }

    // 동일 기기 재로그인 시 구 RT 교체
    @Transactional
    public void deleteByUserIdAndUserAgent(UUID userId, String userAgent) {
        repository.deleteAllByUserIdAndUserAgent(userId, userAgent);
    }

    // 스케쥴러 — 만료 토큰 일괄 정리
    @Transactional
    public int deleteAllExpired() {
        return repository.deleteAllByExpiresAtBefore(Instant.now(clock));
    }

    // RTR — rotated_at IS NULL인 행만 갱신, 1 반환 시 회전 승자 (회전 행은 만료까지 보존)
    @Transactional
    public int markRotated(String tokenHash, Instant now) {
        return repository.markRotated(tokenHash, now);
    }
}
