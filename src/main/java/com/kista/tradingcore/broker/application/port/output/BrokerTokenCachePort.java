package com.kista.tradingcore.broker.application.port.output;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

// 토큰 DB 캐시(broker_tokens) 포트 — 메리츠 전용. Toss 토큰은 메모리 캐시(TossTokenCache)라 쓰지 않는다. 계좌 단위 제거는 AccountTokenEvictionPort 경유
public interface BrokerTokenCachePort {
    // invalidateToken 호출 시 DB에 저장할 센티널 값 — findValidToken이 과거 만료 시각으로 인해 캐시 미스를 유도
    String INVALIDATED_TOKEN = "EXPIRED";

    Optional<String> findValidToken(UUID accountId, OffsetDateTime threshold);
    void saveToken(UUID accountId, String accessToken, OffsetDateTime expiresAt);
    void invalidateToken(UUID accountId, String rejectedAccessToken, OffsetDateTime invalidatedAt);
}
