package com.kista.tradingcore.privacy.adapter.out.persistence;

import com.kista.shared.kernel.StrategyTicker;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface PrivacyTradeBaseJpaRepository extends JpaRepository<PrivacyTradeBaseEntity, UUID> {
    // 중복 체크용 — 정확한 발행일 일치 (>= 쓰면 미래 레코드를 잡아 false 409 발생)
    Optional<PrivacyTradeBaseEntity> findByReleaseDateAndTicker(LocalDate releaseDate, StrategyTicker ticker);

    Optional<PrivacyTradeBaseEntity> findFirstByReleaseDateGreaterThanEqualAndTickerOrderByReleaseDateAsc(LocalDate releaseDate, StrategyTicker ticker);

    @EntityGraph(attributePaths = "orders")
    Optional<PrivacyTradeBaseEntity> findWithOrdersByReleaseDateAndTicker(LocalDate releaseDate, StrategyTicker ticker);

    @EntityGraph(attributePaths = "orders")
    List<PrivacyTradeBaseEntity> findWithOrdersByReleaseDateBetweenAndTicker(LocalDate fromReleaseDate, LocalDate toReleaseDate,
                                                                             StrategyTicker ticker);

    // N+1 방지: id 목록의 마스터를 주문(orders)과 함께 한 번에 로드
    @EntityGraph(attributePaths = "orders")
    List<PrivacyTradeBaseEntity> findWithOrdersByIdIn(Collection<UUID> ids);
}
