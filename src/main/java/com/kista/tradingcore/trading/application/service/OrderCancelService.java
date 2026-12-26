package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.calendar.application.service.SessionTradeDates;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.tradingcore.trading.application.event.OrderCancelFailedEvent;
import com.kista.tradingcore.account.domain.model.Account;
import com.kista.tradingcore.trading.domain.model.CancelResult;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.OrderCancelException;
import com.kista.tradingcore.trading.domain.model.OrderStateConflictException;
import com.kista.tradingcore.broker.domain.model.BrokerCredentialException;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.trading.application.port.output.OrderPort;
import com.kista.tradingcore.trading.application.port.output.StrategyCyclePort;
import com.kista.tradingcore.trading.application.port.output.StrategyPort;
import com.kista.tradingcore.trading.application.service.support.OwnedStrategy;
import com.kista.tradingcore.broker.domain.model.CancelInstruction;
import com.kista.tradingcore.broker.domain.model.CancelOutcome;
import com.kista.tradingcore.broker.application.port.output.BrokerOrderCorrectionPort;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;

// 비-트랜잭션 서비스 — 브로커 취소 HTTP는 트랜잭션 밖에서 실행, DB 상태변경만 OrderCancelStateWriter의 짧은 트랜잭션으로 위임
@Slf4j
@Service
@RequiredArgsConstructor
class OrderCancelService {

    private final OrderPort orderPort;
    private final BrokerOrderCorrectionPort brokerOrderCorrectionPort;
    private final AccountPort accountPort;
    private final StrategyPort strategyPort;
    private final StrategyCyclePort strategyCyclePort;
    private final ApplicationEventPublisher eventPublisher; // 취소 실패 관리자 알림 — 트랜잭션 내부에서 텔레그램 직접 호출 금지, 커밋 후 이벤트로 위임
    private final OrderCancelStateWriter stateWriter; // self-invocation 프록시 미경유 문제 회피 — DB 쓰기 전용 별도 빈
    private final SubmittingOrderAwaiter awaiter;     // 접수 중(SUBMITTING) 주문의 결과 확정 대기
    private final CancelledOrderFillRecorder fillRecorder; // 취소 직후 체결량 기록 — 실패해도 취소 결과 불변
    private final AccountBudgetLock budgetLock; // 정지 전략 취소 대상 확정을 시드 수정(전략 행 → 사이클 행 잠금)과 직렬화 — 교착 방지
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    CancelResult cancelByCycle(UUID strategyId, UUID requesterId) {
        // 소유권 검증: 전략 → 계좌 → 요청자 일치 확인
        OwnedStrategy owned = OwnedStrategy.load(strategyPort, accountPort, strategyId, requesterId);
        return cancelOpenOrders(owned.strategy().id(), owned.account());
    }

    // 정지 전략의 남은 주문 다시 취소 — PAUSED가 아니면 아무것도 취소하지 않고 StrategyStatusConflictException(409)
    // 대상은 PAUSED를 확인한 트랜잭션에서 확정한다 — 도중에 재개돼도 재개 뒤 나온 주문은 취소하지 않는다
    CancelResult cancelPausedOrders(UUID strategyId, UUID requesterId) {
        OwnedStrategy owned = OwnedStrategy.load(strategyPort, accountPort, strategyId, requesterId);
        List<LocalDate> tradeDates = SessionTradeDates.tradeDateCandidates(ZonedDateTime.now(clock));
        // 계좌 락은 대상 확정까지만 — 접수 대기와 증권사 취소는 락 밖
        OrderCancelStateWriter.PausedCancelTargets targets = budgetLock.callForRequest(owned.account().id(),
                () -> stateWriter.claimPausedTargets(strategyId, tradeDates));
        List<Order> placedOrders = new ArrayList<>(targets.placed());
        List<Order> stuckOrders = new ArrayList<>();
        // 접수 중 주문은 건별로 결과를 기다린다 — 사이클 단위로 다시 조회하면 재개 뒤 주문이 섞인다
        for (Order submitting : targets.submitting()) {
            Order settled = awaiter.awaitOrder(submitting);
            if (settled.status() == OrderStatus.PLACED) {
                placedOrders.add(settled);
            } else if (settled.status() == OrderStatus.SUBMITTING) {
                stuckOrders.add(settled);
            }
        }
        CancelResult result = cancelAtBroker(strategyId, owned.account(), targets.deletedPlannedCount(), placedOrders, stuckOrders);
        log.info("[strategyId={}] 정지 전략 남은 주문 취소: cancelledOrders={}, failedOrders={}",
                strategyId, result.cancelledCount(), result.failedCount());
        return result;
    }

    // 전략의 현재 사이클 미체결 주문 정리 — 호출자가 소유권을 이미 검증한 경우(일시중지·삭제·계좌 삭제) 직접 사용
    CancelResult cancelOpenOrders(UUID strategyId, Account account) {
        // 현재 StrategyCycle 조회 — 사이클 단위로 취소 범위 격리, 사이클이 없으면 정리할 주문도 없다
        var latestCycle = strategyCyclePort.findLatestByStrategyId(strategyId);
        if (latestCycle.isEmpty()) {
            return new CancelResult(0, 0);
        }
        var currentCycle = latestCycle.get();
        // 오늘(KST)과 다음 거래일(다음 세션 tradeDate) 둘 다 — 04:00~장마감 리포트 사이 마감 배치가 접수한 오늘 주문도 포함
        ZonedDateTime now = ZonedDateTime.now(clock);
        List<LocalDate> tradeDates = SessionTradeDates.tradeDateCandidates(now);

        // PLANNED 주문 먼저 삭제 — 증권사 미접수이므로 DB만 처리
        int deletedPlannedCount = 0;
        List<Order> placedOrders = new ArrayList<>();
        List<Order> stuckOrders = new ArrayList<>(); // 대기 후에도 접수 결과 미확정 — 증권사에 살아 있을 수 있어 재시도 가능한 실패
        for (LocalDate tradeDate : tradeDates) {
            // 실제 삭제 건수로 집계 — 그 사이 배치가 선점(SUBMITTING)·접수(PLACED)한 행은 삭제되지 않는다
            int plannedCount = stateWriter.deletePlanned(currentCycle.id(), tradeDate);
            if (plannedCount > 0) {
                log.info("[strategyId={}] PLANNED 주문 {}건 삭제 — tradeDate={}", strategyId, plannedCount, tradeDate);
                deletedPlannedCount += plannedCount;
            }
            // 접수 중 주문은 결과가 정해질 때까지 기다린다 — PLACED가 된 건은 바로 아래 조회에 합류한다
            stuckOrders.addAll(awaiter.awaitCycle(currentCycle.id(), tradeDate));
            placedOrders.addAll(orderPort.findPlacedByCycleAndDate(currentCycle.id(), tradeDate));
        }

        return cancelAtBroker(strategyId, account, deletedPlannedCount, placedOrders, stuckOrders);
    }

    // PLACED 주문: 증권사 취소 + DB 상태 변경 (best-effort) — 결과에 이미 지운 PLANNED와 접수 결과 미확정 건을 합산한다
    private CancelResult cancelAtBroker(UUID strategyId, Account account, int deletedPlannedCount,
                                        List<Order> placedOrders, List<Order> stuckOrders) {
        int cancelledCount = deletedPlannedCount;
        List<Order> cancelledPlaced = new ArrayList<>(); // 증권사 취소 후 markCancelled한 주문 — 루프 뒤 체결량 기록 대상
        int failedCount = 0;
        int credentialFailedCount = 0; // 자격증명 오류 실패 — 재시도로 풀리지 않아 삭제를 막지 않는다
        List<String> failures = new ArrayList<>(); // 취소 실패 건 요약 — 커밋 후 알림 1건으로 통지
        for (Order stuck : stuckOrders) {
            log.warn("[orderId={}] 접수 결과 미확정 주문 — 취소 판정 보류", stuck.id());
            failures.add("orderId=" + stuck.id() + ": 접수 결과 미확정(SUBMITTING)");
            failedCount++;
        }

        for (Order order : placedOrders) {
            try {
                CancelOutcome outcome = brokerOrderCorrectionPort
                        .cancel(new CancelInstruction(order.ticker(), order.externalOrderId()), account.toBrokerRef());
                boolean markCancelled = switch (outcome) {
                    case CANCELLED -> true;
                    case ALREADY_FILLED -> {
                        // 취소 직전 체결 확정 — 취소할 잔량이 없어 실패가 아니다. 상태는 마감 리포트가 FILLED로 기록하므로 PLACED로 둔다
                        log.info("[orderId={}] 주문이 이미 체결됨 — 취소 생략: externalOrderId={}", order.id(), order.externalOrderId());
                        yield false;
                    }
                    case ALREADY_CANCELED -> {
                        // 동일 사이클에 대한 중복 취소 요청(경쟁 상태)의 예상된 결과 — 이미 취소된 상태이므로 성공으로 흡수
                        log.info("[orderId={}] 주문이 이미 취소됨 — externalOrderId={}", order.id(), order.externalOrderId());
                        yield true;
                    }
                };
                if (markCancelled) {
                    stateWriter.markCancelled(order.id());
                    cancelledPlaced.add(order);
                    cancelledCount++;
                }
            } catch (Exception e) {
                log.warn("[orderId={}] 주문 취소 실패 — externalOrderId={}: {}",
                        order.id(), order.externalOrderId(), e.getMessage());
                failures.add("orderId=" + order.id() + ", externalOrderId=" + order.externalOrderId()
                        + ": " + e.getMessage());
                failedCount++;
                if (e instanceof BrokerCredentialException) {
                    credentialFailedCount++;
                }
            }
        }

        // 취소 성공분의 체결량을 (거래일, 종목)당 1회 조회해 기록 — 실패는 내부에서 흡수
        fillRecorder.record(cancelledPlaced, account.toBrokerRef());

        // best-effort 실패도 관리자가 인지할 수 있도록 알림 — 트랜잭션 커밋 후 발행(@Transactional 내부 외부 API 호출 금지)
        if (!failures.isEmpty()) {
            eventPublisher.publishEvent(new OrderCancelFailedEvent(strategyId, failedCount, String.join("; ", failures)));
        }

        return new CancelResult(cancelledCount, failedCount, credentialFailedCount);
    }

    void cancelOrder(UUID orderId, UUID requesterId) {
        Order order = orderPort.findById(orderId)
                .orElseThrow(() -> new NoSuchElementException("주문을 찾을 수 없습니다."));

        // 소유권 검증: 주문의 계좌가 요청자 소유인지 확인
        Account account = accountPort.requireOwnedAccount(order.accountId(), requesterId);

        if (order.status() == OrderStatus.PLANNED) {
            // 증권사 미접수 — DB에서만 취소 처리 (PLANNED일 때만 전이)
            try {
                stateWriter.cancelPlanned(orderId);
                return;
            } catch (OrderStateConflictException e) {
                // 읽은 뒤 배치가 접수(PLACED)했거나 정리됨 — 최신 상태로 다시 판정해 PLACED면 증권사 취소로 이어간다
                log.info("[orderId={}] PLANNED 취소 경합 — 최신 상태로 재판정", orderId);
                order = orderPort.findById(orderId)
                        .orElseThrow(() -> new OrderCancelException("취소 가능한 상태가 아닙니다."));
            }
        }

        // 접수 중: 결과가 정해질 때까지 대기 — PLACED가 되면 아래 증권사 취소로 이어간다
        if (order.status() == OrderStatus.SUBMITTING) {
            order = awaiter.awaitOrder(order);
            if (order.status() == OrderStatus.SUBMITTING) {
                throw new OrderCancelException("주문 접수를 처리하는 중입니다. 잠시 후 다시 시도해 주세요.");
            }
        }

        // PLACED 상태: 증권사 취소 후 DB 상태 변경
        if (order.status() != OrderStatus.PLACED) {
            log.info("[orderId={}] 취소 불가 상태 주문 취소 요청: status={}", orderId, order.status());
            throw new OrderCancelException("취소 가능한 상태가 아닙니다.");
        }

        CancelOutcome outcome = brokerOrderCorrectionPort
                .cancel(new CancelInstruction(order.ticker(), order.externalOrderId()), account.toBrokerRef());
        boolean alreadyCanceled = switch (outcome) {
            case CANCELLED -> false;
            case ALREADY_CANCELED -> true;
            // 취소 직전 체결 확정 — 상태는 마감 리포트가 FILLED로 기록하므로 PLACED로 둔다
            case ALREADY_FILLED -> throw new OrderCancelException("이미 체결된 주문이라 취소할 수 없습니다.");
        };
        if (alreadyCanceled) {
            // 동일 주문에 대한 중복 취소 요청(경쟁 상태)의 예상된 결과 — 이미 취소된 상태이므로 성공으로 흡수
            log.info("[orderId={}] 주문이 이미 취소됨 — externalOrderId={}", orderId, order.externalOrderId());
        }
        stateWriter.markCancelled(orderId);
        fillRecorder.record(List.of(order), account.toBrokerRef()); // 취소 직후 체결량 기록
    }
}
