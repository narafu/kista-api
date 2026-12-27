package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.shared.kernel.OrderTiming;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.UUID;

interface OrderJpaRepository extends JpaRepository<OrderEntity, UUID> {
    // strategy_cycle_id + trade_date + status = PLANNED 조건으로 실행 대상 조회
    List<OrderEntity> findByStrategyCycleIdAndTradeDateAndStatus(
            UUID strategyCycleId, LocalDate tradeDate, OrderStatus status);

    // 사이클·거래일 내 증권사 주문번호 존재 여부 (수동 체결 보정 중복 반영 방지 — 주문번호는 일자별 채번이라 거래일 포함)
    boolean existsByStrategyCycleIdAndTradeDateAndExternalOrderId(UUID strategyCycleId, LocalDate tradeDate, String externalOrderId);

    // 사이클·거래일의 PLANNED 주문 일괄 삭제 — 단일 DELETE문이라 행 잠금 대기 후 status를 재평가한다
    // (파생 delete는 잠금 없는 SELECT 후 id별 DELETE라 그 사이 PLACED로 바뀐 행까지 지워 증권사 주문을 고아로 만든다)
    @Modifying
    @Query("DELETE FROM OrderEntity o WHERE o.strategyCycleId = :strategyCycleId AND o.tradeDate = :tradeDate AND o.status = :status")
    int deleteAllByStrategyCycleIdAndTradeDateAndStatus(
            @Param("strategyCycleId") UUID strategyCycleId, @Param("tradeDate") LocalDate tradeDate,
            @Param("status") OrderStatus status);

    // 지난 거래일에 남은 PLANNED를 FAILED로 일괄 전이 — 단일 UPDATE문이라 행 잠금 대기 후 status를 재평가한다
    // 주의: 'PLANNED'/'FAILED'는 OrderStatus name() 값
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query(value = """
            UPDATE trading.orders SET status = 'FAILED', updated_at = now()
            WHERE status = 'PLANNED' AND trade_date < :before
            """, nativeQuery = true)
    int failPlannedBefore(@Param("before") LocalDate before);

    // 상태 목록 조회 — 호출자는 열린 주문(PLANNED·SUBMITTING·PLACED)을 넘긴다 (스케쥴러 재계산 skip 판정)
    List<OrderEntity> findByStrategyCycleIdAndTradeDateAndStatusIn(
            UUID strategyCycleId, LocalDate tradeDate, List<OrderStatus> statuses);

    // 여러 사이클의 열린 주문 배치 조회 (미리보기 N+1 방지)
    List<OrderEntity> findByStrategyCycleIdInAndTradeDateAndStatusIn(
            Collection<UUID> strategyCycleIds, LocalDate tradeDate, List<OrderStatus> statuses);

    // 기간 내 증권사에 접수됐거나 체결된 주문이 있는 accountId 목록 (이상징후 감지용 N+1 방지)
    // 접수 뒤 미체결로 취소된 주문(CANCELLED + 접수번호)은 포함, 접수 전 취소·실패·대기 주문은 제외. 상태값은 OrderStatus enum name()
    @Query(value = """
            SELECT DISTINCT account_id FROM trading.orders
            WHERE trade_date BETWEEN :from AND :to
              AND (status IN ('PLACED', 'PARTIALLY_FILLED', 'FILLED')
                   OR (status = 'CANCELLED' AND external_order_id IS NOT NULL))
            """, nativeQuery = true)
    List<UUID> findDistinctAccountIdsByTradeDateBetween(
            @Param("from") LocalDate from,
            @Param("to") LocalDate to);

    // 계좌·날짜 기준 PLANNED·SUBMITTING BUY 합계 (예수금 체크용 — SUBMITTING은 증권사 차감 여부 불명이라 보수적으로 포함)
    // 주의: 'PLANNED'/'BUY'는 OrderStatus/OrderDirection enum name() 값 — enum 이름 변경 시 이 쿼리도 수정 필요
    @Query(value = """
            SELECT COALESCE(SUM(price * quantity), 0)
            FROM trading.orders
            WHERE account_id = :accountId
              AND trade_date = :tradeDate
              AND status IN ('PLANNED', 'SUBMITTING')
              AND direction = 'BUY'
            """, nativeQuery = true)
    BigDecimal sumPlannedBuyAmountByAccountIdAndTradeDate(
            @Param("accountId") UUID accountId,
            @Param("tradeDate") LocalDate tradeDate);

    // 계좌·거래일·종목 기준 미접수/접수 완료 SELL 예약 수량 합계 (판매가능수량 중복 배정 방지용)
    // PostgreSQL SUM(numeric)은 numeric을 반환하므로 BigDecimal로 수신한다
    @Query(value = """
            SELECT COALESCE(SUM(quantity), 0)
            FROM trading.orders
            WHERE account_id = :accountId
              AND trade_date = :tradeDate
              AND ticker = :ticker
              AND direction = 'SELL'
              AND status IN ('PLANNED', 'SUBMITTING', 'PLACED')
            """, nativeQuery = true)
    BigDecimal sumPlannedOrPlacedSellQuantityByAccountIdAndTradeDateAndTicker(
            @Param("accountId") UUID accountId,
            @Param("tradeDate") LocalDate tradeDate,
            @Param("ticker") String ticker);


    // 유저 기준 기간 체결 주문 조회 — 체결 판정은 filled_quantity > 0 (취소 전 부분 체결된 CANCELLED 포함) (account 경유 JOIN — 대시보드 배치 조회용, 모의계좌를 뺀 전체 계좌 합산)
    @Query(value = """
            SELECT o.* FROM trading.orders o
            JOIN trading.accounts a ON o.account_id = a.id
            WHERE a.user_id = :userId
              AND o.trade_date BETWEEN :from AND :to
              AND o.filled_quantity > 0
              AND a.deleted_at IS NULL
              AND a.broker <> 'MOCK'
            ORDER BY o.trade_date DESC, o.created_at DESC
            """, nativeQuery = true)
    List<OrderEntity> findFilledByUserIdAndTradeDateBetween(
            @Param("userId") UUID userId,
            @Param("from") LocalDate from,
            @Param("to") LocalDate to);

    // 전략 기준 기간 내 주문 전체 조회 — strategy_cycle 경유 JOIN
    @Query(value = """
            SELECT o.* FROM trading.orders o
            JOIN trading.strategy_cycle sc ON o.strategy_cycle_id = sc.id
            WHERE sc.strategy_id = :strategyId
              AND o.trade_date BETWEEN :from AND :to
            ORDER BY o.trade_date DESC, o.created_at DESC
            """, nativeQuery = true)
    List<OrderEntity> findByStrategyIdAndTradeDateBetweenOrderByTradeDateDesc(
            @Param("strategyId") UUID strategyId,
            @Param("from") LocalDate from,
            @Param("to") LocalDate to);

    // 전략의 끝나지 않은 주문 — 거래일과 사이클을 가리지 않는다
    @Query(value = """
            SELECT o.* FROM trading.orders o
            JOIN trading.strategy_cycle sc ON o.strategy_cycle_id = sc.id
            WHERE sc.strategy_id = :strategyId AND o.status IN (:statuses)
            ORDER BY o.trade_date, o.created_at
            """, nativeQuery = true)
    List<OrderEntity> findByStrategyIdAndStatusIn(@Param("strategyId") UUID strategyId, @Param("statuses") Collection<String> statuses);

    // 지금 원장에 반영될 주문 — 진행 중 사이클의 주문. VR은 롤오버가 보유를 새 사이클로 이어 주므로 끝난 사이클의 주문도 포함한다
    // 주의: 'VR'은 StrategyType enum name() 값 — enum 이름 변경 시 이 쿼리도 수정 필요
    @Query(value = """
            SELECT o.* FROM trading.orders o
            JOIN trading.strategy_cycle sc ON o.strategy_cycle_id = sc.id
            JOIN trading.strategy s ON sc.strategy_id = s.id
            WHERE sc.strategy_id = :strategyId
              AND (sc.end_date IS NULL OR s.type = 'VR')
              AND o.trade_date = :tradeDate
            """, nativeQuery = true)
    List<OrderEntity> findCurrentLedgerOrdersByTradeDate(
            @Param("strategyId") UUID strategyId,
            @Param("tradeDate") LocalDate tradeDate);

    // AT_OPEN 타이밍 PLANNED 주문 조회 (개장 스케쥴러 즉시 선접수용)
    List<OrderEntity> findByStrategyCycleIdAndTradeDateAndTimingAndStatus(
            UUID strategyCycleId, LocalDate tradeDate, OrderTiming timing, OrderStatus status);

    // 사이클 기준 BUY 체결금액 합계 (VR 전략 누적 매수금 계산용) — 체결 판정은 filled_quantity > 0 (취소 전 부분 체결된 CANCELLED 포함)
    // orders 테이블은 soft-delete 없음 — deleted_at 조건 불필요
    @Query(value = """
            SELECT COALESCE(SUM(filled_quantity * filled_price), 0)
            FROM trading.orders
            WHERE strategy_cycle_id = :strategyCycleId
              AND direction = 'BUY'
              AND filled_quantity > 0
            """, nativeQuery = true)
    BigDecimal sumFilledBuyAmountByCycleId(@Param("strategyCycleId") UUID strategyCycleId);
}
