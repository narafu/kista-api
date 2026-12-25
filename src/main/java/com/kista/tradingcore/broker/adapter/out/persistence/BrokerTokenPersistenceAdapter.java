package com.kista.tradingcore.broker.adapter.out.persistence;

import com.kista.tradingcore.broker.application.port.output.AccountTokenEvictionPort;
import com.kista.tradingcore.broker.application.port.output.BrokerTokenCachePort;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;

@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE) // BrokerTokenJpaRepository가 package-private
// broker_tokens(메리츠 토큰) 저장소 — 계좌 단위 제거(AccountTokenEvictionPort)도 여기서 한다.
// Toss 토큰은 client_id 키 메모리 캐시(TossTokenCache)라 계좌 단위로 지울 대상이 없다
public class BrokerTokenPersistenceAdapter implements BrokerTokenCachePort, AccountTokenEvictionPort {

    private final BrokerTokenJpaRepository repository;

    @Override
    public Optional<String> findValidToken(UUID accountId, OffsetDateTime now) {
        // account_id + 만료 시각 기준으로 유효 토큰 조회
        return repository.findValidToken(accountId, now).map(BrokerTokenEntity::getAccessToken);
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void saveToken(UUID accountId, String accessToken, OffsetDateTime expiresAt) {
        // accountId를 PK로 upsert (Spring Data: 기존 행이면 UPDATE, 없으면 INSERT)
        repository.save(new BrokerTokenEntity(accountId, accessToken, expiresAt));
    }

    @Override
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void invalidateToken(UUID accountId, String rejectedAccessToken, OffsetDateTime invalidatedAt) {
        // 암호문은 매번 달라 쿼리 조건으로 비교할 수 없다 — 풀어서 비교한다
        repository.findForUpdate(accountId)
                .filter(token -> rejectedAccessToken.equals(token.getAccessToken()))
                .ifPresent(token -> token.invalidate(INVALIDATED_TOKEN, invalidatedAt));
    }

    @Override
    @Transactional // bulk delete는 트랜잭션 필수 — 기본 REQUIRED라 탈퇴 정리 트랜잭션에 합류(REQUIRES_NEW 금지)
    public void evict(Collection<UUID> accountIds) {
        if (accountIds.isEmpty()) return;
        repository.deleteAllByIdInBatch(accountIds);
    }
}
