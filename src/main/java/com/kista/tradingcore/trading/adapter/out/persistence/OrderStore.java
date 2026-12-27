package com.kista.tradingcore.trading.adapter.out.persistence;

import com.kista.tradingcore.trading.domain.model.StrategyOrderView;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.tradingcore.trading.domain.model.AdminOrderFilter;
import com.kista.tradingcore.trading.domain.model.AdminOrderPageQuery;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.StrategyOrderFilter;
import com.kista.tradingcore.trading.domain.model.StrategyOrderPageQuery;
import com.kista.tradingcore.trading.domain.model.SubmittingOrder;
import com.kista.tradingcore.trading.domain.model.OrderStateConflictException;
import com.kista.shared.kernel.Quantities;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.trading.application.port.output.OrderPort;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityNotFoundException;
import jakarta.persistence.LockModeType;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;

@Slf4j
@Component
@RequiredArgsConstructor(access = AccessLevel.PACKAGE) // OrderJpaRepository가 package-private
public class OrderStore implements OrderPort {

    // 열린 주문 — 슬롯 점유·재계산 skip·이중 실행 판정 (SUBMITTING은 접수 결과 미확정이라 점유로 본다)
    private static final List<OrderStatus> OPEN_STATUSES =
            List.of(OrderStatus.PLANNED, OrderStatus.SUBMITTING, OrderStatus.PLACED);

    private final OrderJpaRepository repository;
    private final EntityManager entityManager; // 상태 전이 시 행 잠금 + 최신 상태 refresh

    // 계획 주문 일괄 저장 (신규 PLANNED 상태)
    public void saveAll(List<Order> orders) {
        // Order → Entity 변환 후 일괄 저장 (id=null → Hibernate UUID 자동 생성)
        repository.saveAll(orders.stream().map(this::toEntity).toList());
    }

    // 주문 단건 저장 후 id가 채워진 도메인 반환 (선점 전 id 확보용)
    public Order save(Order order) {
        // 단건 저장 — id=null이면 Hibernate가 UUID v7 생성, 채워진 id로 도메인 반환
        return toDomain(repository.save(toEntity(order)));
    }

    // 증권사 접수 직전 선점 — PLANNED에서만 SUBMITTING 전이, 그 사이 취소·삭제·재캡됐으면 OrderStateConflictException(HTTP를 보내지 않는다)
    @Transactional
    public void markSubmitting(UUID orderId) {
        // 행 잠금 후 PLANNED에서만 SUBMITTING 전이 — 그 사이 취소·삭제·재캡 취소됐으면 경합(호출자는 HTTP를 보내지 않는다)
        OrderEntity e = lockOrConflict(orderId);
        requireStatus(e, OrderStatus.PLANNED);
        e.setStatus(OrderStatus.SUBMITTING); // updated_at 갱신 = 선점 시각
        repository.save(e);
    }

    // 사이클·거래일의 접수 진행 중(SUBMITTING) 주문 + 선점 시각 — 잔류 대사·취소 대기·리포트 경고용
    public List<SubmittingOrder> findSubmittingByCycleAndDate(UUID strategyCycleId, LocalDate tradeDate) {
        // 선점 시각은 updated_at — SUBMITTING 동안 다른 갱신 경로가 없다
        return repository.findByStrategyCycleIdAndTradeDateAndStatus(strategyCycleId, tradeDate, OrderStatus.SUBMITTING)
                .stream().map(e -> new SubmittingOrder(toDomain(e), e.getUpdatedAt())).toList();
    }

    // 특정 사이클·날짜의 PLANNED 주문 조회 (waitForOrderTime 이후 실행 단계에서 호출)
    public List<Order> findPlannedByCycleAndDate(UUID strategyCycleId, LocalDate tradeDate) {
        // PLANNED 상태인 오늘 계획 주문만 조회
        return toDomainList(repository.findByStrategyCycleIdAndTradeDateAndStatus(
                strategyCycleId, tradeDate, OrderStatus.PLANNED));
    }

    // 특정 사이클·날짜의 PLACED 주문 조회 (이중 실행 방지용)
    public List<Order> findPlacedByCycleAndDate(UUID strategyCycleId, LocalDate tradeDate) {
        // 이중 실행 방지용 — PLACED 주문 조회
        return toDomainList(repository.findByStrategyCycleIdAndTradeDateAndStatus(
                strategyCycleId, tradeDate, OrderStatus.PLACED));
    }

    // 특정 사이클·거래일의 CANCELLED 주문 조회 (당일 취소 전 부분 체결분의 원장 반영용 — 체결 필터의 자기 주문 판정)
    public List<Order> findCancelledByCycleAndDate(UUID strategyCycleId, LocalDate tradeDate) {
        return toDomainList(repository.findByStrategyCycleIdAndTradeDateAndStatus(
                strategyCycleId, tradeDate, OrderStatus.CANCELLED));
    }

    // 증권사 주문 접수 완료 후 PLACED 상태 + externalOrderId 기록 — SUBMITTING에서만 전이(같은 접수번호 PLACED면 멱등), 아니면 OrderStateConflictException
    @Transactional
    public void markPlaced(UUID orderId, String externalOrderId) {
        // 행 잠금 후 SUBMITTING에서만 PLACED 전이 — 선점 뒤 다른 경로가 상태를 바꿨으면 경합으로 알린다
        OrderEntity e = lockOrConflict(orderId);
        // 1차 시도가 커밋된 뒤 예외로 재시도된 경우 — 같은 접수번호면 멱등 성공
        if (e.getStatus() == OrderStatus.PLACED && externalOrderId.equals(e.getExternalOrderId())) return;
        requireStatus(e, OrderStatus.SUBMITTING);
        e.setStatus(OrderStatus.PLACED);
        e.setExternalOrderId(externalOrderId);
        repository.save(e);
    }

    // 증권사 미접수(PLANNED) 주문 취소 — PLANNED에서만 전이, 배치가 먼저 접수했거나 삭제됐으면 OrderStateConflictException
    @Transactional
    public void cancelPlanned(UUID orderId) {
        // 행 잠금 후 PLANNED에서만 CANCELLED 전이 — 배치가 먼저 접수(PLACED)했으면 경합으로 알린다
        OrderEntity e = lockOrConflict(orderId);
        requireStatus(e, OrderStatus.PLANNED);
        e.setStatus(OrderStatus.CANCELLED);
        // 취소 뒤 같은 트랜잭션에서 같은 슬롯에 새 PLANNED를 넣는 경로(가격 보정)가 있다 — 커밋 flush는 INSERT가 UPDATE보다 먼저라 uq_orders_live_slot 위반이 된다
        repository.saveAndFlush(e);
    }

    // 사이클·거래일 내 같은 증권사 주문번호 주문 존재 여부 (수동 체결 보정 중복 반영 방지 — 주문번호는 일자별 채번)
    public boolean existsByStrategyCycleIdAndTradeDateAndExternalOrderId(UUID strategyCycleId, LocalDate tradeDate, String externalOrderId) {
        return repository.existsByStrategyCycleIdAndTradeDateAndExternalOrderId(strategyCycleId, tradeDate, externalOrderId);
    }

    // 행 잠금 + DB 최신 상태 재조회 — 같은 트랜잭션에서 먼저 읽어 둔 스냅샷(예: 재캡의 BUY 조회)은
    // 잠금 쿼리로도 갱신되지 않으므로 refresh로 그 사이 커밋된 취소·삭제를 반영한다
    private OrderEntity lockOrConflict(UUID orderId) {
        OrderEntity e = repository.findById(orderId)
                .orElseThrow(() -> deletedConflict(orderId));
        try {
            entityManager.flush(); // 같은 트랜잭션의 미반영 변경을 먼저 내려 refresh가 덮어쓰지 않게 한다
            entityManager.refresh(e, LockModeType.PESSIMISTIC_WRITE);
        } catch (EntityNotFoundException deleted) {
            throw deletedConflict(orderId);
        }
        return e;
    }

    private static OrderStateConflictException deletedConflict(UUID orderId) {
        return new OrderStateConflictException("주문이 삭제됨: orderId=" + orderId);
    }

    private static void requireStatus(OrderEntity e, OrderStatus expected) {
        if (e.getStatus() != expected) {
            throw new OrderStateConflictException("주문 상태 경합: orderId=" + e.getId()
                    + ", expected=" + expected + ", actual=" + e.getStatus());
        }
    }

    // 관리자 전체 주문 keyset 조회 — 필터·커서는 있는 것만, 정렬 trade_date DESC, id DESC
    @Override
    public List<Order> findPageForAdmin(AdminOrderPageQuery q) {
        AdminOrderFilter f = q.filter();
        // 필터·커서는 있는 것만 조건으로 붙인다(조건 문자열은 고정 리터럴, 값은 전부 바인딩)
        StringBuilder sql = new StringBuilder("SELECT o.* FROM trading.orders o WHERE 1 = 1");
        Map<String, Object> params = new HashMap<>();
        if (f.from() != null) {
            sql.append(" AND o.trade_date >= :from");
            params.put("from", f.from());
        }
        if (f.to() != null) {
            sql.append(" AND o.trade_date <= :to");
            params.put("to", f.to());
        }
        if (f.accountId() != null) {
            sql.append(" AND o.account_id = :accountId");
            params.put("accountId", f.accountId());
        }
        // 소유자 필터는 살아 있는 계좌만 본다 — 응답의 소유자 매핑(관리자 계좌 맵)도 삭제 계좌를 빼므로 같은 범위로 맞춘다
        if (f.userId() != null) {
            sql.append(" AND o.account_id IN (SELECT a.id FROM trading.accounts a WHERE a.user_id = :userId AND a.deleted_at IS NULL)");
            params.put("userId", f.userId());
        }
        if (f.strategyId() != null) {
            sql.append(" AND o.strategy_cycle_id IN (SELECT sc.id FROM trading.strategy_cycle sc WHERE sc.strategy_id = :strategyId)");
            params.put("strategyId", f.strategyId());
        }
        // 방향·상태는 VARCHAR enum 컬럼이라 상수명으로 바인딩한다
        if (f.direction() != null) {
            sql.append(" AND o.direction = :direction");
            params.put("direction", f.direction().name());
        }
        if (f.status() != null) {
            sql.append(" AND o.status = :status");
            params.put("status", f.status().name());
        }
        // keyset: 정렬(trade_date DESC, id DESC)상 커서 행 다음만
        if (q.cursorTradeDate() != null) {
            sql.append(" AND (o.trade_date, o.id) < (:cursorDate, :cursorId)");
            params.put("cursorDate", q.cursorTradeDate());
            params.put("cursorId", q.cursorId());
        }
        sql.append(" ORDER BY o.trade_date DESC, o.id DESC");
        if (q.limit() != null) {
            sql.append(" LIMIT :limit");
            params.put("limit", q.limit());
        }
        var query = entityManager.createNativeQuery(sql.toString(), OrderEntity.class);
        params.forEach(query::setParameter);
        @SuppressWarnings("unchecked")
        List<OrderEntity> rows = query.getResultList();
        return toDomainList(rows);
    }

    // 기간 내 distinct accountId 목록 조회 (이상징후 감지용 N+1 방지)
    @Override
    public List<UUID> findDistinctAccountIdsByTradeDateBetween(LocalDate from, LocalDate to) {
        return repository.findDistinctAccountIdsByTradeDateBetween(from, to);
    }

    // 단건 조회 (취소 전 상태 확인용)
    public Optional<Order> findById(UUID orderId) {
        return repository.findById(orderId).map(this::toDomain);
    }

    // id 목록 일괄 조회 (DCA 회차 이력의 주문 조인용)
    public List<Order> findAllByIds(Collection<UUID> ids) {
        return toDomainList(repository.findAllById(ids));
    }

    // 사이클·거래일의 PLANNED 주문 일괄 삭제 — 접수 중 PLACED로 바뀐 행은 지우지 않음, 실제 삭제 건수 반환
    @Transactional
    public int failUnsubmittedBefore(LocalDate before) {
        return repository.failPlannedBefore(before);
    }

    @Transactional
    public int deletePlannedByCycleAndDate(UUID strategyCycleId, LocalDate tradeDate) {
        // PLANNED 주문만 정리 — 접수 중 PLACED로 바뀐 행은 건드리지 않음, 실제 삭제 건수 반환
        return repository.deleteAllByStrategyCycleIdAndTradeDateAndStatus(
                strategyCycleId, tradeDate, OrderStatus.PLANNED);
    }

    // 오늘 열린 주문(PLANNED·SUBMITTING·PLACED) 조회 (슬롯 점유·재실행 이중 주문 판정용)
    public List<Order> findPlannedOrPlacedByCycleAndDate(UUID strategyCycleId, LocalDate tradeDate) {
        // 열린 주문(PLANNED·SUBMITTING·PLACED) — 재실행이 이미 있는 슬롯을 다시 만들지 않게 판정한다
        return toDomainList(repository.findByStrategyCycleIdAndTradeDateAndStatusIn(
                strategyCycleId, tradeDate,
                OPEN_STATUSES));
    }

    // 여러 사이클의 오늘 열린 주문(PLANNED·SUBMITTING·PLACED) 배치 조회 (미리보기 N+1 방지) — strategyCycleId 기준 그룹핑
    public Map<UUID, List<Order>> findPlannedOrPlacedByCycleIdsAndDate(
            Collection<UUID> strategyCycleIds, LocalDate tradeDate) {
        // 미리보기 배치 조회 — 계좌 내 전략 N개의 사이클마다 개별 조회하던 것을 1회로 축소
        if (strategyCycleIds.isEmpty()) return Map.of();
        return toDomainList(repository.findByStrategyCycleIdInAndTradeDateAndStatusIn(
                strategyCycleIds, tradeDate,
                OPEN_STATUSES))
                .stream()
                .collect(Collectors.groupingBy(Order::strategyCycleId));
    }

    // 계좌 기준 당일 PLANNED·SUBMITTING BUY 주문 합계 (예수금 체크 — 타 전략 점유분 차감용, SUBMITTING은 보수적 이중 차감)
    public BigDecimal sumPlannedBuyByAccountAndDate(UUID accountId, LocalDate tradeDate) {
        // 계좌 기준 당일 PLANNED BUY 합계 — 타 전략 점유분 차감 계산에 사용
        return repository.sumPlannedBuyAmountByAccountIdAndTradeDate(accountId, tradeDate);
    }

    // 계좌·거래일·종목 기준 PLANNED/SUBMITTING/PLACED SELL 예약 수량 합계 (판매가능수량 중복 배정 방지용)
    public int sumPlannedOrPlacedSellQuantityByAccountAndDateAndTicker(
            UUID accountId, LocalDate tradeDate, StrategyTicker ticker) {
        // 같은 계좌·거래일(KST)·ticker의 미체결 SELL 예약 수량을 합산한다
        BigDecimal quantity = repository.sumPlannedOrPlacedSellQuantityByAccountIdAndTradeDateAndTicker(
                accountId, tradeDate, ticker.name());
        return quantity != null ? quantity.intValueExact() : 0; // SELL 예약 전용
    }

    // 유저 기준 체결 주문 조회(filled_quantity > 0 — 취소 전 부분 체결된 CANCELLED 포함) (대시보드 배치 조회 — 보유 계좌 전체 합산, 1회 조회)
    @Override
    public List<Order> findFilledByUser(UUID userId, LocalDate from, LocalDate to) {
        return toDomainList(repository.findFilledByUserIdAndTradeDateBetween(userId, from, to));
    }

    // 전략 기준 기간 내 주문 전체 조회 (사용자 주문내역 탭용) — strategy_cycle을 통한 JOIN 필요
    public List<Order> findByStrategyId(UUID strategyId, LocalDate from, LocalDate to) {
        return toDomainList(repository.findByStrategyIdAndTradeDateBetweenOrderByTradeDateDesc(
                strategyId, from, to));
    }

    // 전략의 끝나지 않은 주문(PLANNED·SUBMITTING·PLACED) — 거래일을 가리지 않는다
    public List<Order> findOpenByStrategyId(UUID strategyId) {
        return toDomainList(repository.findByStrategyIdAndStatusIn(strategyId, OPEN_STATUSES.stream().map(Enum::name).toList()));
    }

    // 지금 원장에 반영될 거래일 주문 — 마감 리포트의 집계 대상과 리포트 대기 판정이 함께 쓴다
    // 청산으로 끝난 사이클의 주문은 새 사이클 원장과 무관해 뺀다. VR은 보유가 이어지므로(늦은 리포트가 롤오버한 뒤 옛 사이클에 접수된 주문) 포함한다
    public List<Order> findCurrentLedgerOrders(UUID strategyId, LocalDate tradeDate) {
        return toDomainList(repository.findCurrentLedgerOrdersByTradeDate(strategyId, tradeDate));
    }

    // 전략 기준 주문 내역 keyset 페이지 조회 (trade_date DESC, id DESC) — 필터는 선택, limit건까지
    public List<StrategyOrderView> findPageByStrategy(StrategyOrderPageQuery q) {
        // 필터·커서는 있는 것만 조건으로 붙인다(조건 문자열은 고정 리터럴, 값은 전부 바인딩)
        StringBuilder sql = new StringBuilder("""
                SELECT o.* FROM trading.orders o
                JOIN trading.strategy_cycle sc ON o.strategy_cycle_id = sc.id
                WHERE sc.strategy_id = :strategyId
                """);
        StrategyOrderFilter f = q.filter();
        Map<String, Object> params = new HashMap<>();
        params.put("strategyId", q.strategyId());
        if (f.from() != null) {
            sql.append(" AND o.trade_date >= :from");
            params.put("from", f.from());
        }
        if (f.to() != null) {
            sql.append(" AND o.trade_date <= :to");
            params.put("to", f.to());
        }
        if (f.direction() != null) {
            sql.append(" AND o.direction = :direction");
            params.put("direction", f.direction().name());
        }
        if (f.orderType() != null) {
            sql.append(" AND o.order_type = :orderType");
            params.put("orderType", f.orderType().name());
        }
        if (f.status() != null) {
            sql.append(" AND o.status = :status");
            params.put("status", f.status().name());
        }
        if (f.hasFill()) sql.append(" AND o.filled_quantity > 0"); // null(미확인)·0(미체결)은 빠진다
        // keyset: 정렬(trade_date DESC, id DESC)상 커서 행 다음만
        if (q.cursorTradeDate() != null) {
            sql.append(" AND (o.trade_date, o.id) < (:cursorDate, :cursorId)");
            params.put("cursorDate", q.cursorTradeDate());
            params.put("cursorId", q.cursorId());
        }
        sql.append(" ORDER BY o.trade_date DESC, o.id DESC LIMIT :limit");
        params.put("limit", q.limit());
        var query = entityManager.createNativeQuery(sql.toString(), OrderEntity.class);
        params.forEach(query::setParameter);
        @SuppressWarnings("unchecked")
        List<OrderEntity> rows = query.getResultList();
        return rows.stream().map(e -> new StrategyOrderView(e.getId(), e.getTradeDate(), e.getDirection(), e.getOrderType(),
                Quantities.normalize(e.getQuantity()), e.getPrice(), e.getStatus(), // numeric(20,8) 꼬리 0 제거
                Quantities.normalize(e.getFilledQuantity()), e.getFilledPrice())).toList();
    }

    // AT_OPEN + PLANNED 주문 조회 (개장 스케쥴러 선접수용)
    public List<Order> findAtOpenPlannedByCycleAndDate(UUID strategyCycleId, LocalDate tradeDate) {
        // AT_OPEN + PLANNED 주문만 조회 — 개장 시 즉시 선접수 대상
        return toDomainList(repository.findByStrategyCycleIdAndTradeDateAndTimingAndStatus(
                strategyCycleId, tradeDate, OrderTiming.AT_OPEN, OrderStatus.PLANNED));
    }

    // 사이클 기준 BUY 체결금액 합계(취소 전 부분 체결된 CANCELLED 포함) (VR 전략 누적 매수금 계산용)
    public BigDecimal sumFilledBuyAmountByCycleId(UUID strategyCycleId) {
        // BUY 체결금액 합계(취소 전 부분 체결 포함) — 결과 없으면 ZERO (COALESCE 보장)
        BigDecimal result = repository.sumFilledBuyAmountByCycleId(strategyCycleId);
        return result != null ? result : BigDecimal.ZERO;
    }

    // 취소 완료 또는 미체결 → CANCELLED 상태로 변경
    public void markCancelled(UUID orderId) {
        // 증권사 상태 우선 설계(취소 후 체결은 markFilled(…, CANCELLED)로 기록)는 유지하되,
        // 이미 체결(FILLED·PARTIALLY_FILLED)로 기록된 행을 늦게 도착한 취소 판정이 덮어쓰지 못하게 막는다
        OrderEntity e = repository.findById(orderId)
                .orElseThrow(() -> new IllegalStateException("주문을 찾을 수 없습니다."));
        if (e.getStatus() == OrderStatus.FILLED || e.getStatus() == OrderStatus.PARTIALLY_FILLED) {
            log.warn("[orderId={}] 이미 체결된 주문이라 CANCELLED로 바꾸지 않습니다: status={}", orderId, e.getStatus());
            return;
        }
        e.setStatus(OrderStatus.CANCELLED);
        repository.save(e); // 명시적 save로 CANCELLED 상태 기록
    }

    // 증권사 확정 거절 → FAILED 상태로 변경 — SUBMITTING에서만 전이, 아니면 OrderStateConflictException
    @Transactional
    public void markFailed(UUID orderId) {
        // 증권사 확정 거절 — SUBMITTING에서만 FAILED 전이 (결과 불명은 SUBMITTING 유지 — 호출자가 판정)
        OrderEntity e = lockOrConflict(orderId);
        requireStatus(e, OrderStatus.SUBMITTING);
        e.setStatus(OrderStatus.FAILED);
        repository.save(e);
    }

    // 체결 완료 → FILLED 또는 PARTIALLY_FILLED 상태 + 체결 수량·가중평균가 기록
    public void markFilled(UUID orderId, BigDecimal filledQuantity, BigDecimal filledPrice, OrderStatus status) {
        // 체결 완료: 상태 + 체결 수량/가중평균가 기록
        mutate(orderId, e -> {
            e.setStatus(status);
            e.setFilledQuantity(filledQuantity);
            e.setFilledPrice(filledPrice);
        });
    }

    // 취소 주문의 체결량 기록 — 체결은 줄지 않으므로 이미 더 크게 기록된 값이나 리포트가 확정한 체결을 늦게 도착한 조회 결과로 덮지 않는다
    @Transactional
    public void recordCancelledFill(UUID orderId, BigDecimal filledQuantity, BigDecimal filledPrice) {
        OrderEntity e = lockOrConflict(orderId);
        if (e.getStatus() != OrderStatus.CANCELLED
                || e.getFilledQuantity() != null && e.getFilledQuantity().compareTo(filledQuantity) > 0) {
            log.info("[orderId={}] 취소 체결 기록 건너뜀 — 이미 더 최신 기록: status={}, filledQuantity={}", orderId, e.getStatus(), e.getFilledQuantity());
            return;
        }
        e.setFilledQuantity(filledQuantity);
        e.setFilledPrice(filledPrice);
        repository.save(e);
    }

    // 엔티티 목록 → 도메인 목록 일괄 변환
    private List<Order> toDomainList(List<OrderEntity> entities) {
        return entities.stream().map(this::toDomain).toList();
    }

    // 주문 엔티티 조회 → 변경 → 명시적 save (dirty checking 대신 명시적 저장 유지)
    private void mutate(UUID orderId, Consumer<OrderEntity> change) {
        OrderEntity e = repository.findById(orderId)
                .orElseThrow(() -> new IllegalStateException("주문을 찾을 수 없습니다."));
        change.accept(e);
        repository.save(e);
    }

    private OrderEntity toEntity(Order o) {
        OrderEntity e = new OrderEntity();
        e.setAccountId(o.accountId());
        e.setStrategyCycleId(o.strategyCycleId());
        e.setTradeDate(o.tradeDate()); // KST 거래일 그대로 저장 (변환 없음)
        e.setTicker(o.ticker());
        e.setOrderType(o.orderType());
        e.setTiming(o.timing());
        e.setDirection(o.direction());
        e.setOrderLeg(o.orderLeg());
        e.setQuantity(o.quantity()); // quantity는 모든 저장 경로에서 non-null 보장 (Order.fromPlanned/withPrice 팩토리 int 파라미터)
        e.setPrice(o.price());
        e.setStatus(o.status());
        e.setExternalOrderId(o.externalOrderId());
        e.setFilledQuantity(o.filledQuantity());
        e.setFilledPrice(o.filledPrice());
        return e;
    }

    private Order toDomain(OrderEntity e) {
        return new Order(
                e.getId(), e.getAccountId(), e.getStrategyCycleId(), e.getTradeDate(), e.getTicker(), // KST 거래일 그대로 복원
                e.getOrderType(), e.getTiming(), e.getDirection(), e.getOrderLeg(), e.getQuantity(), e.getPrice(),
                e.getStatus(), e.getExternalOrderId(), e.getFilledQuantity(), e.getFilledPrice()
        );
    }
}

