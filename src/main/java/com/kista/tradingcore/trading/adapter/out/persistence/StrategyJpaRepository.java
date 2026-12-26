package com.kista.tradingcore.trading.adapter.out.persistence;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.shared.kernel.StrategyTicker;

interface StrategyJpaRepository extends JpaRepository<StrategyEntity, UUID> {

    interface CycleStrategySummaryProjection {
        UUID getCycleId();
        UUID getStrategyId();
        String getStrategyType();
    }

    @Query(value = """
            SELECT sc.id AS cycleId, s.id AS strategyId, s.type AS strategyType
            FROM trading.strategy_cycle sc
            JOIN trading.strategy s ON sc.strategy_id = s.id
            WHERE sc.id IN :cycleIds
              AND s.deleted_at IS NULL
            """, nativeQuery = true)
    List<CycleStrategySummaryProjection> findStrategySummariesByCycleIds(@Param("cycleIds") Collection<UUID> cycleIds);

    // 계좌 ID로 전략 목록 조회 (1:N, @SQLRestriction 자동 적용)
    List<StrategyEntity> findAllByAccountId(UUID accountId);

    // 여러 계좌 ID 일괄 조회 (관리자 계좌 목록 전략 표시용)
    List<StrategyEntity> findAllByAccountIdIn(Collection<UUID> accountIds);

    // 같은 계좌·종목의 전략 조회 (@SQLRestriction이 soft delete 제외)
    List<StrategyEntity> findAllByAccountIdAndTicker(UUID accountId, StrategyTicker ticker);

    // ACTIVE 사용자의 ACTIVE 전략 전체 조회 (스케쥴러용) — 소프트 삭제 행 명시적 제외
    // 사용자 활성 여부는 호출자가 root 원본에서 구한 활성 id 목록(a.user_id IN)으로 거른다 — root 소유 users 비의존
    @Query(value = """
            SELECT s.* FROM trading.strategy s
            JOIN trading.accounts a ON s.account_id = a.id
            WHERE a.user_id IN (:activeUserIds) AND s.status = 'ACTIVE'
              AND s.deleted_at IS NULL AND a.deleted_at IS NULL
            """, nativeQuery = true)
    List<StrategyEntity> findAllActiveStrategies(@Param("activeUserIds") List<UUID> activeUserIds);

    // 정지·보관 전략 중 진행 중 사이클(end_date null)에 당일 접수 주문(상태 무관)이 있는 전략 — 마감 배치가 체결을 원장에 반영하는 리포트 전용
    @Query(value = """
            SELECT s.* FROM trading.strategy s
            JOIN trading.accounts a ON s.account_id = a.id
            WHERE a.user_id IN (:activeUserIds) AND s.status IN ('PAUSED', 'ARCHIVED')
              AND s.deleted_at IS NULL AND a.deleted_at IS NULL
              AND EXISTS (SELECT 1 FROM trading.orders o JOIN trading.strategy_cycle sc ON o.strategy_cycle_id = sc.id
                          WHERE sc.strategy_id = s.id AND sc.end_date IS NULL
                            AND o.trade_date = :tradeDate AND o.external_order_id IS NOT NULL
                            AND o.order_leg <> :unknownLeg)
            """, nativeQuery = true)
    List<StrategyEntity> findNotActiveWithReportableOrders(@Param("tradeDate") LocalDate tradeDate, @Param("unknownLeg") String unknownLeg,
                                                               @Param("activeUserIds") List<UUID> activeUserIds);

    // 보관(ARCHIVED)은 한 방향 — 오래된 스냅샷 저장이 보관을 덮어쓰지 않도록 조건부 갱신(벌크 UPDATE는 감사 필드를 안 채우므로 updatedAt 직접 설정)
    @Modifying
    @Query("UPDATE StrategyEntity s SET s.status = :status, s.updatedAt = :now WHERE s.id = :id AND s.status <> com.kista.tradingcore.trading.domain.model.StrategyStatus.ARCHIVED")
    int updateStatusUnlessArchived(@Param("id") UUID id, @Param("status") StrategyStatus status, @Param("now") Instant now);

    // ACTIVE 확인 + 공유 잠금 — 진행 중인 정지·삭제 UPDATE가 있으면 기다렸다가 바뀐 행으로 조건을 다시 본다(native라 1차 캐시를 거치지 않는다)
    // FOR UPDATE가 아닌 이유: 버전·사이클 INSERT의 FK 잠금(KEY SHARE)까지 막을 필요가 없다
    @Query(value = "SELECT s.id FROM trading.strategy s WHERE s.id = :id AND s.status = 'ACTIVE' AND s.deleted_at IS NULL FOR SHARE", nativeQuery = true)
    Optional<UUID> lockActiveById(@Param("id") UUID id);

    // PAUSED 확인 + 공유 잠금 — 진행 중인 재개 UPDATE가 있으면 기다렸다가 바뀐 행으로 조건을 다시 본다(잠금 방식은 lockActiveById와 같다)
    @Query(value = "SELECT s.id FROM trading.strategy s WHERE s.id = :id AND s.status = 'PAUSED' AND s.deleted_at IS NULL FOR SHARE", nativeQuery = true)
    Optional<UUID> lockPausedById(@Param("id") UUID id);

    // 재시작 정책(자동 시작 여부·재투자 비율)만 조건부 갱신 — 보관(ARCHIVED) 행은 건드리지 않는다(벌크 UPDATE라 updatedAt 직접 설정)
    @Modifying
    @Query("UPDATE StrategyEntity s SET s.cycleAutoStart = :autoStart, s.cycleReinvestPercent = :reinvestPercent, s.updatedAt = :now WHERE s.id = :id AND s.status <> com.kista.tradingcore.trading.domain.model.StrategyStatus.ARCHIVED")
    int updateCycleRestartUnlessArchived(@Param("id") UUID id, @Param("autoStart") boolean autoStart,
                                         @Param("reinvestPercent") int reinvestPercent, @Param("now") Instant now);

    // 보관 확정 — PAUSED일 때만 ARCHIVED로(마지막 확인 뒤 재개된 전략을 덮어쓰지 않는다)
    @Modifying
    @Query("UPDATE StrategyEntity s SET s.status = com.kista.tradingcore.trading.domain.model.StrategyStatus.ARCHIVED, s.updatedAt = :now WHERE s.id = :id AND s.status = com.kista.tradingcore.trading.domain.model.StrategyStatus.PAUSED")
    int archiveIfPaused(@Param("id") UUID id, @Param("now") Instant now);

    @Modifying
    @Query("UPDATE StrategyEntity s SET s.deletedAt = :now WHERE s.id = :id AND s.deletedAt IS NULL")
    void softDeleteById(@Param("id") UUID id, @Param("now") Instant now);

    @Modifying
    @Query("UPDATE StrategyEntity s SET s.deletedAt = :now WHERE s.accountId = :accountId AND s.deletedAt IS NULL")
    void softDeleteByAccountId(@Param("accountId") UUID accountId, @Param("now") Instant now);

    // 사용자 계좌에 속한 모든 전략 소프트 삭제 (계정 탈퇴 cascade)
    @Modifying
    @Query(value = """
            UPDATE trading.strategy s SET deleted_at = :now
            FROM trading.accounts a WHERE s.account_id = a.id
            AND a.user_id = :userId AND s.deleted_at IS NULL
            """, nativeQuery = true)
    void softDeleteByUserId(@Param("userId") UUID userId, @Param("now") Instant now);
}
