package com.kista.tradingcore.trading.adapter.out.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

interface StrategyInfiniteJpaRepository extends JpaRepository<StrategyInfiniteEntity, UUID> {

    // 전략의 현재 버전(version_no 최대)의 INFINITE 상세 — 현재 버전에 상세가 없으면 빈 값
    @Query(value = """
            SELECT siv.* FROM trading.strategy_infinite_version siv
            JOIN trading.strategy_version sv ON siv.strategy_version_id = sv.id
            WHERE sv.strategy_id = :strategyId
              AND sv.version_no = (SELECT MAX(v.version_no) FROM trading.strategy_version v WHERE v.strategy_id = sv.strategy_id)
            """, nativeQuery = true)
    Optional<StrategyInfiniteEntity> findActiveByStrategyId(@Param("strategyId") UUID strategyId);
}
