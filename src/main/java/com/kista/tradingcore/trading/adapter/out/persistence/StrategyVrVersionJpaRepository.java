package com.kista.tradingcore.trading.adapter.out.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

// strategy_vr_version 테이블 — 버전 id가 PK, 현재 버전은 strategy_version.version_no 최대
interface StrategyVrVersionJpaRepository extends JpaRepository<StrategyVrVersionEntity, UUID> {

    // 전략의 현재 버전(version_no 최대)의 VR 상세 — 현재 버전에 상세가 없으면 옛 버전으로 내려가지 않고 빈 값
    @Query(value = """
            SELECT svv.* FROM trading.strategy_vr_version svv
            JOIN trading.strategy_version sv ON svv.strategy_version_id = sv.id
            WHERE sv.strategy_id = :strategyId
              AND sv.version_no = (SELECT MAX(v.version_no) FROM trading.strategy_version v WHERE v.strategy_id = sv.strategy_id)
            """, nativeQuery = true)
    Optional<StrategyVrVersionEntity> findActiveByStrategyId(@Param("strategyId") UUID strategyId);
}
