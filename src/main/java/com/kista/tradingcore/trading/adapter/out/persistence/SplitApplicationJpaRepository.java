package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.tradingcore.trading.domain.model.SplitApplicationStatus;
import org.jspecify.annotations.Nullable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

interface SplitApplicationJpaRepository extends JpaRepository<SplitApplicationEntity, UUID> {

    Optional<SplitApplicationEntity> findByStockSplitIdAndStrategyId(UUID stockSplitId, UUID strategyId);

    List<SplitApplicationEntity> findByStockSplitIdOrderById(UUID stockSplitId);

    List<SplitApplicationEntity> findByStrategyIdAndStatus(UUID strategyId, SplitApplicationStatus status);

    // 분할 대상 전략(보관·삭제 전략과 삭제 계좌 제외, 분할일 전에 만든 것)마다 PENDING 1행 — 이미 있으면 건너뛴다. 동시에 넣는 트랜잭션끼리 교착하지 않게 id 순으로 넣는다
    @Modifying(flushAutomatically = true)
    @Query(value = """
            INSERT INTO trading.strategy_split_application (id, strategy_id, stock_split_id, strategy_cycle_id, status)
            SELECT uuidv7(), s.id, :splitId,
                   (SELECT c.id FROM trading.strategy_cycle c WHERE c.strategy_id = s.id ORDER BY c.created_at DESC LIMIT 1),
                   'PENDING'
            FROM trading.strategy s
            JOIN trading.accounts a ON a.id = s.account_id
            WHERE s.ticker = :ticker AND s.status <> 'ARCHIVED' AND s.created_at < :createdBefore
              AND s.deleted_at IS NULL AND a.deleted_at IS NULL
            ORDER BY s.id
            ON CONFLICT (strategy_id, stock_split_id) DO NOTHING
            """, nativeQuery = true)
    int insertPending(@Param("splitId") UUID splitId, @Param("ticker") String ticker, @Param("createdBefore") Instant createdBefore);

    // insertPending과 같은 대상 중 아직 반영(APPLIED)하지 않은 전략 수 — 대기 기록이 생기기 전에도 센다
    @Query(value = """
            SELECT count(*)
            FROM trading.strategy s
            JOIN trading.accounts a ON a.id = s.account_id
            WHERE s.ticker = :ticker AND s.status <> 'ARCHIVED' AND s.created_at < :createdBefore
              AND s.deleted_at IS NULL AND a.deleted_at IS NULL
              AND NOT EXISTS (SELECT 1 FROM trading.strategy_split_application p
                              WHERE p.strategy_id = s.id AND p.stock_split_id = :splitId AND p.status = 'APPLIED')
            """, nativeQuery = true)
    int countUnapplied(@Param("splitId") UUID splitId, @Param("ticker") String ticker, @Param("createdBefore") Instant createdBefore);

    // 해제(DISMISSED)한 분할의 PENDING은 차단 대상이 아니다
    @Query(value = """
            SELECT DISTINCT a.strategy_id FROM trading.strategy_split_application a
            JOIN trading_ref.stock_split s ON s.id = a.stock_split_id
            WHERE a.status = 'PENDING' AND s.status <> 'DISMISSED' AND a.strategy_id IN (:strategyIds)
              AND (CAST(:exDateTo AS date) IS NULL OR s.ex_date <= CAST(:exDateTo AS date))
            """, nativeQuery = true)
    List<UUID> findPendingStrategyIds(@Param("strategyIds") Collection<UUID> strategyIds, @Nullable @Param("exDateTo") LocalDate exDateTo);

    @Query(value = """
            SELECT DISTINCT a.strategy_id FROM trading.strategy_split_application a
            JOIN trading_ref.stock_split s ON s.id = a.stock_split_id
            WHERE a.status = 'APPLIED' AND a.strategy_id IN (:strategyIds) AND s.ex_date > :exDate
            """, nativeQuery = true)
    List<UUID> findStrategyIdsAppliedAfter(@Param("strategyIds") Collection<UUID> strategyIds, @Param("exDate") LocalDate exDate);

    // 반영이 추가한 포지션 행 중 해당 사이클에 속한 것
    @Query(value = """
            SELECT a.cycle_position_id FROM trading.strategy_split_application a
            JOIN trading.cycle_position p ON p.id = a.cycle_position_id
            WHERE a.status = 'APPLIED' AND p.strategy_cycle_id IN (:cycleIds)
            """, nativeQuery = true)
    List<UUID> findConversionPositionIds(@Param("cycleIds") Collection<UUID> cycleIds);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            DELETE FROM trading.strategy_split_application WHERE stock_split_id = :splitId AND status = 'PENDING'
            """, nativeQuery = true)
    void deletePending(@Param("splitId") UUID splitId);

    // PENDING → APPLIED 조건부 전이 — 반환값 1이면 전이
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE trading.strategy_split_application
            SET status = 'APPLIED', strategy_cycle_id = :cycleId, cycle_position_id = :positionId, cash_in_lieu = :cashInLieu,
                before_holdings = :beforeHoldings, before_avg_price = :beforeAvgPrice, before_closing_price = :beforeClosingPrice,
                applied_holdings = :appliedHoldings, applied_avg_price = :appliedAvgPrice, applied_closing_price = :appliedClosingPrice,
                applied_by = :appliedBy, applied_at = :appliedAt, updated_at = now()
            WHERE id = :id AND status = 'PENDING'
            """, nativeQuery = true)
    int markApplied(@Param("id") UUID id, @Param("cycleId") UUID cycleId, @Param("positionId") UUID positionId,
                    @Param("cashInLieu") BigDecimal cashInLieu,
                    @Param("beforeHoldings") BigDecimal beforeHoldings, @Param("beforeAvgPrice") BigDecimal beforeAvgPrice,
                    @Param("beforeClosingPrice") BigDecimal beforeClosingPrice,
                    @Param("appliedHoldings") BigDecimal appliedHoldings, @Param("appliedAvgPrice") BigDecimal appliedAvgPrice,
                    @Param("appliedClosingPrice") BigDecimal appliedClosingPrice,
                    @Param("appliedBy") UUID appliedBy, @Param("appliedAt") Instant appliedAt);

    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE trading.strategy_split_application SET cash_in_lieu = :amount, updated_at = now()
            WHERE id = :id AND status = 'APPLIED' AND cash_in_lieu IS NULL
            """, nativeQuery = true)
    int recordCashInLieu(@Param("id") UUID id, @Param("amount") BigDecimal amount);
}
