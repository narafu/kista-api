package com.kista.tradingcore.trading.adapter.out.persistence;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface StrategyCycleJpaRepository extends JpaRepository<StrategyCycleEntity, UUID> {

    // 사이클 단위 동시 실행 직렬화용 row lock — 트랜잭션 종료까지 보유 (BuyOrderPriceCapper 등)
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT sc FROM StrategyCycleEntity sc WHERE sc.id = :id")
    Optional<StrategyCycleEntity> lockById(@Param("id") UUID id);

    // 전략의 현재 사이클 — createdAt 최신 1건
    Optional<StrategyCycleEntity> findTop1ByStrategyIdOrderByCreatedAtDesc(UUID strategyId);

    // 전략의 최초 사이클 — createdAt 가장 오래된 1건
    Optional<StrategyCycleEntity> findTop1ByStrategyIdOrderByCreatedAtAsc(UUID strategyId);

    // 여러 전략의 전체 사이클 배치 조회 (통계용) — createdAt 오름차순
    List<StrategyCycleEntity> findByStrategyIdInOrderByCreatedAtAsc(
            Collection<UUID> strategyIds);

    // 여러 전략의 현재 사이클 배치 조회 (목록 조회 N+1 방지) — strategy_id별 createdAt 최신 1건 (id DESC tie-break)
    @Query(value = """
            SELECT DISTINCT ON (strategy_id) *
            FROM trading.strategy_cycle
            WHERE strategy_id IN (:strategyIds)
            ORDER BY strategy_id, created_at DESC, id DESC
            """, nativeQuery = true)
    List<StrategyCycleEntity> findLatestByStrategyIdIn(@Param("strategyIds") Collection<UUID> strategyIds);

    // 여러 전략의 최초 사이클 배치 조회 — strategy_id별 createdAt 최초 1건 (id ASC tie-break)
    @Query(value = """
            SELECT DISTINCT ON (strategy_id) *
            FROM trading.strategy_cycle
            WHERE strategy_id IN (:strategyIds)
            ORDER BY strategy_id, created_at ASC, id ASC
            """, nativeQuery = true)
    List<StrategyCycleEntity> findFirstByStrategyIdIn(@Param("strategyIds") Collection<UUID> strategyIds);

    // 사이클 갱신용 단건 조회 — 삭제된 전략의 사이클은 없는 것으로 본다
    @Query("SELECT sc FROM StrategyCycleEntity sc WHERE sc.id = :id AND EXISTS (SELECT 1 FROM StrategyEntity s WHERE s.id = sc.strategyId AND s.deletedAt IS NULL)")
    Optional<StrategyCycleEntity> findLiveById(@Param("id") UUID id);
}
