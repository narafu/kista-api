package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.tradingcore.trading.application.port.output.OrderPort;
import com.kista.tradingcore.trading.application.port.output.StrategyCyclePort;
import com.kista.tradingcore.trading.application.port.output.StrategyPort;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyStatusConflictException;
import com.kista.tradingcore.trading.domain.model.SubmittingOrder;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

// OrderCancelService의 브로커 취소 HTTP를 트랜잭션 밖으로 빼기 위한 DB 상태변경 전용 헬퍼
// 같은 클래스 내 @Transactional self-invocation은 프록시를 타지 않으므로 별도 빈으로 분리
// 메서드는 반드시 public — Spring 기본 proxy 모드는 non-public @Transactional을 무시(no-op)함
@Service
@RequiredArgsConstructor
class OrderCancelStateWriter {

    private final OrderPort orderPort;
    private final StrategyCyclePort strategyCyclePort; // 계획 저장·재캡과 같은 사이클 행 잠금
    private final StrategyPort strategyPort;           // PAUSED 재확인 — 재개와 직렬화

    // 정지 전략의 취소 대상 — 삭제한 PLANNED 건수와, 증권사 취소가 필요한 접수 중(SUBMITTING)·접수 완료(PLACED) 주문
    record PausedCancelTargets(int deletedPlannedCount, List<Order> submitting, List<Order> placed) {}

    // PAUSED일 때만 PLANNED를 지우고 취소할 주문을 확정한다 — 재개는 이 커밋을 기다리므로 재개 뒤 나온 주문은 대상에 들지 않는다
    @Transactional
    public PausedCancelTargets claimPausedTargets(UUID strategyId, List<LocalDate> tradeDates) {
        // 잠금 순서는 계획 저장·재개와 같은 사이클 행 → 전략 행. 반대 순서인 시드 수정과는 호출자의 계좌 락(AccountBudgetLock)으로 겹치지 않는다
        Optional<StrategyCycle> cycle = strategyCyclePort.findLatestByStrategyId(strategyId);
        cycle.ifPresent(c -> strategyCyclePort.lockForUpdate(c.id()));
        if (!strategyPort.lockIfPaused(strategyId)) {
            throw new StrategyStatusConflictException("일시중지된 전략만 남은 주문을 취소할 수 있습니다.");
        }
        if (cycle.isEmpty()) {
            return new PausedCancelTargets(0, List.of(), List.of());
        }
        UUID cycleId = cycle.get().id();
        int deletedPlannedCount = 0;
        List<Order> submitting = new ArrayList<>();
        List<Order> placed = new ArrayList<>();
        for (LocalDate tradeDate : tradeDates) {
            deletedPlannedCount += orderPort.deletePlannedByCycleAndDate(cycleId, tradeDate);
            // 접수 중을 먼저 읽는다 — 두 조회 사이에 접수가 끝난 주문을 놓치지 않는다(양쪽에 잡히면 접수 중으로만 센다)
            List<Order> inFlight = orderPort.findSubmittingByCycleAndDate(cycleId, tradeDate).stream().map(SubmittingOrder::order).toList();
            List<UUID> inFlightIds = inFlight.stream().map(Order::id).toList();
            submitting.addAll(inFlight);
            orderPort.findPlacedByCycleAndDate(cycleId, tradeDate).stream()
                    .filter(order -> !inFlightIds.contains(order.id()))
                    .forEach(placed::add);
        }
        return new PausedCancelTargets(deletedPlannedCount, submitting, placed);
    }

    @Transactional
    public int deletePlanned(UUID strategyCycleId, LocalDate tradeDate) {
        // 재캡이 PLANNED를 새 행으로 바꾸는 중이면 커밋을 기다린다 — 기다리지 않으면 새 행을 못 보고 남겨 정지 뒤 접수된다
        strategyCyclePort.lockForUpdate(strategyCycleId);
        // PLANNED 주문 삭제 — 증권사 미접수분이므로 DB만 짧은 트랜잭션으로 처리, 실제 삭제 건수 반환
        return orderPort.deletePlannedByCycleAndDate(strategyCycleId, tradeDate);
    }

    @Transactional
    public void cancelPlanned(UUID orderId) {
        // 증권사 미접수 주문 취소 — PLANNED일 때만, 아니면 OrderStateConflictException(호출자가 최신 상태로 재판정)
        orderPort.cancelPlanned(orderId);
    }

    @Transactional
    public void markCancelled(UUID orderId) {
        // 브로커 취소 성공 직후에만 호출 — 성공분만 건별 짧은 트랜잭션으로 커밋
        orderPort.markCancelled(orderId);
    }

    @Transactional
    public void recordCancelledFill(UUID orderId, BigDecimal filledQuantity, @Nullable BigDecimal filledPrice) {
        // 취소 직후 조회한 체결량 기록 — 상태는 CANCELLED 유지(마감 리포트가 같은 호출로 덮어써도 값이 같다)
        orderPort.markFilled(orderId, filledQuantity, filledPrice, OrderStatus.CANCELLED);
    }
}
