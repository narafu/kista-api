package com.kista.tradingcore.trading.adapter.out.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface StrategyVersionJpaRepository extends JpaRepository<StrategyVersionEntity, UUID> {

    // 전략의 현재 버전 — version_no 최대 1건
    Optional<StrategyVersionEntity> findTop1ByStrategyIdOrderByVersionNoDesc(UUID strategyId);

    // 여러 전략의 현재 버전 배치 조회 (목록 조회 N+1 방지) — strategy_id별 version_no 최대 1건 (id DESC tie-break)
    @Query(value = """
            SELECT DISTINCT ON (strategy_id) *
            FROM trading.strategy_version
            WHERE strategy_id IN (:strategyIds)
            ORDER BY strategy_id, version_no DESC, created_at DESC, id DESC
            """, nativeQuery = true)
    List<StrategyVersionEntity> findActiveByStrategyIdIn(@Param("strategyIds") Collection<UUID> strategyIds);

    // 다음 버전 번호 계산용 MAX — 현재 버전 번호와 같다
    @Query(value = "SELECT COALESCE(MAX(version_no), 0) FROM trading.strategy_version WHERE strategy_id = :strategyId", nativeQuery = true)
    int findMaxVersionNoByStrategyId(@Param("strategyId") UUID strategyId);
}
