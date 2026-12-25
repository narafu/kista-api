package com.kista.tradingcore.broker.adapter.out.persistence;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;

interface BrokerTokenJpaRepository extends JpaRepository<BrokerTokenEntity, UUID> {

    @Query("SELECT e FROM BrokerTokenEntity e WHERE e.accountId = :accountId AND e.expiresAt > :now")
    Optional<BrokerTokenEntity> findValidToken(@Param("accountId") UUID accountId, @Param("now") OffsetDateTime now);

    // 거절된 토큰 비교와 무효화 사이에 다른 스레드가 새 토큰을 저장하지 못하게 행을 잠근다
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT e FROM BrokerTokenEntity e WHERE e.accountId = :accountId")
    Optional<BrokerTokenEntity> findForUpdate(@Param("accountId") UUID accountId);
}
