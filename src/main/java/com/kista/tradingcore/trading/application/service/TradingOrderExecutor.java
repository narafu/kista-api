package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.DcaSkipReason;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import com.kista.tradingcore.trading.application.event.TradingProblemEvent;
import com.kista.tradingcore.trading.application.event.InsufficientBalanceEvent;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import com.kista.tradingcore.trading.domain.model.TradingBatchStep;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.OrderStateConflictException;
import com.kista.tradingcore.matching.domain.model.DcaRule;
import com.kista.tradingcore.matching.domain.model.PlanState;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.InfiniteStrategy;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

// 증권사 접수: 잔류 SUBMITTING 대사 → BUY 가격 보정 → PLANNED 건별 선점·접수(OrderSubmitter) — 결과 불명 주문은 SUBMITTING으로 남아 재접수되지 않는다
@Component
@RequiredArgsConstructor
@Slf4j
class TradingOrderExecutor {

    private final OrderStore orderStore;
    private final BuyOrderPriceCapper buyOrderPriceCapper;
    private final CycleOrderStrategies cycleOrderStrategies;
    private final StrategyLedgerBudget ledgerBudget;        // 재캡이 BUY 총액을 늘릴 때만 사이클 원장 잔여 조회
    private final AccountBudgetLock accountBudgetLock;      // 계좌별 재캡 예산 산정 직렬화 — 후보 계획 승인+저장과 같은 락
    private final OrderSubmitter orderSubmitter;            // 건별 선점 → 접수 → PLACED/FAILED 기록
    private final OrderSubmissionReconciler reconciler;     // 접수 전 잔류 SUBMITTING 대사(Toss 멱등 재요청·알림)
    private final ApplicationEventPublisher eventPublisher; // 잔고·수량 부족 거절의 사용자 알림, 접수 중단·알림 실패의 관리자 알림
    private final DcaExecutionRecorder dcaRecorder;         // 회차 판정 전략(DCA)은 알림 대신 회차 skip 기록
    private final MarketCalendarPort marketCalendarPort;    // 거래일의 실제 마감 시각
    private final Clock clock;                              // 주문별 접수 마감 확인

    // AT_OPEN PLANNED 주문 접수 — 개장 스케쥴러 선접수용
    // BUY cap 보정을 AT_OPEN 스코프(BuyOrderPriceCapper.capIfNeeded(mode, atOpen=true, ...))로 적용한 뒤
    // AT_OPEN PLANNED만 재조회해 접수한다 — 동일 사이클에 공존 가능한 AT_CLOSE PLANNED(미도래)는 건드리지 않는다
    // (findPlannedByCycleAndDate를 그대로 쓰면 접수 전 AT_CLOSE 주문까지 캡 재산정 대상이 되는 버그가 발생함)
    List<Order> placeAtOpenOrders(LocalDate tradeDate, TradingAccount account, StrategyCycle cycle,
                                  BigDecimal currentPrice, PlanState planState, Strategy strategy) {
        reconciler.reconcile(cycle.id(), tradeDate, account, strategy.id());
        applyCap(true, tradeDate, account, cycle, currentPrice, planState, strategy);
        List<Order> atOpenOrders = orderStore.findAtOpenPlannedByCycleAndDate(cycle.id(), tradeDate);
        if (atOpenOrders.isEmpty()) {
            log.info("[accountId={}] 개장 선접수할 주문 없음", account.id());
            return List.of();
        }
        PlaceResult result = placeEach(atOpenOrders, account, null);
        reportInsufficient(result, tradeDate, account, strategy);
        reportUnplaced(result, account, strategy);
        List<Order> placed = result.placed();
        log.info("[accountId={}] 개장 주문 {}건 선접수 (성공/{} 시도)", account.id(), placed.size(), atOpenOrders.size());
        return placed;
    }

    // BuyOrderPriceCapper.capIfNeeded 적용 여부는 전략의 needsCapCheck()로 결정 — 상태 가드는
    // applyCap에 있다 (capIfNeeded는 @Transactional이라 내부에 두면 skip 케이스마다 빈 트랜잭션이 열림)
    List<Order> placeOrders(LocalDate today, TradingAccount account, StrategyCycle cycle,
                            BigDecimal currentPrice, PlanState planState, Strategy strategy) {
        // 조회 실패나 휴장 시 마감 시각을 추정하지 않고 신규 접수를 중단한다
        Instant cutoff = marketCalendarPort.findSession(today)
                .orElseThrow(() -> new IllegalStateException("휴장일에는 마감 주문을 접수할 수 없습니다."))
                .closeAt().minus(TradingBatchStep.PLACEMENT_MARGIN);
        if (!clock.instant().isBefore(cutoff)) {
            String message = "[마감 접수 중단] 접수 마감 경과 — 계좌 " + account.nickname();
            log.warn("[accountId={}] {}", account.id(), message);
            eventPublisher.publishEvent(new TradingErrorEvent(message));
            notifyCutoff(orderStore.findPlannedByCycleAndDate(cycle.id(), today).size(), account, strategy);
            return List.of();
        }
        reconciler.reconcile(cycle.id(), today, account, strategy.id());
        applyCap(false, today, account, cycle, currentPrice, planState, strategy);
        List<Order> planned = orderStore.findPlannedByCycleAndDate(cycle.id(), today);
        PlaceResult result = placeEach(planned, account, cutoff);
        reportInsufficient(result, today, account, strategy);
        reportUnplaced(result, account, strategy);
        List<Order> placed = result.placed();
        log.info("[accountId={}] 주문 {}건 접수 (성공/{} 시도)", account.id(), placed.size(), planned.size());
        return placed;
    }

    // AT_OPEN/AT_CLOSE 공용 BUY 가격 캡 디스패치 — needsCapCheck() skip 가드를 여기서 걸어
    // BuyOrderPriceCapper.capIfNeeded(@Transactional)가 skip 케이스에 호출되지 않도록 한다(빈 트랜잭션 오픈 방지)
    private void applyCap(boolean atOpen, LocalDate date, TradingAccount account, StrategyCycle cycle,
                          BigDecimal currentPrice, PlanState planState, Strategy strategy) {
        try {
            capWithBudget(atOpen, date, account, cycle, currentPrice, planState, strategy);
        } catch (OrderStateConflictException | PessimisticLockingFailureException e) {
            // 재캡 대상 BUY가 그 사이 사용자 취소·정리됨(또는 일시중지 일괄 삭제와 행 잠금 데드락) —
            // 재캡 트랜잭션은 통째로 롤백, 남은 PLANNED를 그대로 접수한다
            log.warn("[accountId={}] BUY 재캡 중 주문 상태 경합 — 재캡 생략: {}", account.id(), e.getMessage());
        }
    }

    private void capWithBudget(boolean atOpen, LocalDate date, TradingAccount account, StrategyCycle cycle,
                               BigDecimal currentPrice, PlanState planState, Strategy strategy) {
        if (currentPrice == null) return;
        CycleOrderStrategy<?> orderStrategy = cycleOrderStrategies.of(strategy.type());
        if (!orderStrategy.needsCapCheck(planState)) return;
        if (!buyOrderPriceCapper.capIfNeeded(strategy.type(), atOpen, date, account, cycle.id(),
                currentPrice, planState, strategy.ticker(), null)) return;

        // 재캡이 BUY 총액을 늘림 — 사이클 원장 잔여(같은 날 PLANNED·SUBMITTING·PLACED BUY 차감 후)를 예산으로 재시도한다.
        // 자기 스코프 원본 PLANNED BUY는 remaining이 이미 뺐으므로 capper가 되돌려 더한다.
        // 같은 계좌의 "원장 조회 → 재캡 커밋"을 직렬화해 동시 재캡끼리 같은 여유분을 이중 사용하지 않게 한다(접수는 락 밖 — 계좌 사이는 병렬, 같은 계좌 안은 PLACEMENT_ORDER 순차)
        try {
            accountBudgetLock.call(account.id(), () -> {
                return buyOrderPriceCapper.capIfNeeded(strategy.type(), atOpen, date, account, cycle.id(),
                        currentPrice, planState, strategy.ticker(), ledgerBudget.remaining(cycle, date));
            });
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt(); // placeEach 상단 체크가 남은 접수를 중단
        }
    }

    // 주문 목록을 개별 접수 — 건별로 선점(SUBMITTING) 후 접수, 실패·선점 경합 주문은 건너뛰고 다음 주문 계속
    private PlaceResult placeEach(List<Order> unordered, TradingAccount account, Instant cutoff) {
        // INFINITE 보정 주문은 마지막에 접수 — 증권사는 접수 시 지정가 전체를 묶으므로 예수금이 모자라면 거절이 보정에만 생기고 base는 접수된다
        // (조회 순서가 비결정적이라 명시 정렬, 정렬은 안정적이라 나머지 순서는 유지)
        List<Order> orders = unordered.stream()
                .sorted(Comparator.comparing((Order o) -> InfiniteStrategy.isCorrectionLeg(o.orderLeg())))
                .toList();
        List<Order> placed = new ArrayList<>();
        List<Order> insufficient = new ArrayList<>();
        int rejected = 0;
        int cutOff = 0;
        for (int i = 0; i < orders.size(); i++) {
            // 대기나 앞선 주문 처리 중 접수 마감을 넘으면 남은 주문은 전송하지 않는다
            if (cutoff != null && !clock.instant().isBefore(cutoff)) {
                String message = "[마감 접수 중단] 접수 마감 경과 — 남은 주문 " + (orders.size() - i) + "건";
                log.warn("[accountId={}] {}", account.id(), message);
                eventPublisher.publishEvent(new TradingErrorEvent(message));
                cutOff = orders.size() - i;
                break;
            }
            // 주문 간격이 이미 충분히 벌어져(정상적인 왕복 지연) 게이트가 대기 없이 즉시 반환하는 경우
            // 아래 체크만으로는 놓친다 — 매 주문 시도 전에 별도로 확인한다
            if (Thread.currentThread().isInterrupted()) {
                log.warn("[accountId={}] 인터럽트 감지 — 남은 주문 {}건 접수 중단", account.id(), orders.size() - i);
                break;
            }
            Order p = orders.get(i);
            OrderSubmitter.Submission submission = orderSubmitter.submit(p, account.brokerRef(), account.nickname());
            if (submission.outcome() == OrderSubmitter.Outcome.PLACED) {
                placed.add(p.withPlaced(submission.externalOrderId()));
            } else if (submission.outcome() == OrderSubmitter.Outcome.INSUFFICIENT_FUNDS) {
                insufficient.add(p);
            }
            // 어댑터 HTTP 클라이언트가 대기 중 인터럽트를 감지하면 확정 거절로 전파한다 — 이 주문만
            // FAILED로 남기고 나머지 주문은 중단한다
            if (Thread.currentThread().isInterrupted()) {
                log.warn("[accountId={}] 인터럽트 감지 — 남은 주문 접수 중단", account.id());
                break;
            }
            // 인터럽트로 못 보낸 주문은 위에서 빠져나가 세지 않는다 — 배치 중단 알림이 따로 나간다
            if (submission.outcome() == OrderSubmitter.Outcome.REJECTED) rejected++;
        }
        return new PlaceResult(placed, insufficient, rejected, cutOff);
    }

    // 접수 결과 — placed: 접수 성공, insufficient: 증권사 잔고·수량 부족으로 거절된 주문(BUY·SELL 혼재 가능),
    // rejected: 그 밖의 확정 거절 건수, cutOff: 접수 마감을 넘겨 보내지 않은 건수
    private record PlaceResult(List<Order> placed, List<Order> insufficient, int rejected, int cutOff) {}

    // 거절·접수 마감으로 못 낸 주문을 사용자에게 알린다 — 거절 원문은 내부 정보라 관리자 알림(OrderSubmitter)에만 싣는다
    private void reportUnplaced(PlaceResult result, TradingAccount account, Strategy strategy) {
        if (result.rejected() > 0) {
            notifyUser(account, strategy, "증권사가 주문 %d건을 거절해 접수하지 못했습니다%s. 관리자가 확인 중입니다."
                    .formatted(result.rejected(), result.placed().isEmpty() ? "" : "(일부 접수)"));
        }
        notifyCutoff(result.cutOff(), account, strategy);
    }

    private void notifyCutoff(int unsent, TradingAccount account, Strategy strategy) {
        if (unsent == 0) return;
        notifyUser(account, strategy, "접수 마감 시각이 지나 주문 %d건을 내지 않았습니다. 관리자가 확인 중입니다.".formatted(unsent));
    }

    // 알림 실패가 접수 결과를 막지 않게 격리 — 문구 앞머리는 TradingBatchGuard.notifySkipped와 같다
    private void notifyUser(TradingAccount account, Strategy strategy, String message) {
        try {
            eventPublisher.publishEvent(new TradingProblemEvent(account.userId(), "주문 건너뜀",
                    "[%s %s %s] %s".formatted(account.nickname(), strategy.ticker(), strategy.type().getDescription(), message)));
        } catch (Exception e) {
            log.warn("[strategyId={}] 사용자 알림 실패: {}", strategy.id(), e.getMessage());
        }
    }

    // 잔고·수량 부족 거절을 사용자 알림으로 전달 — 전략·방향당 1건(DCA는 회차 skip 기록), 알림 실패가 접수 결과를 막지 않게 격리
    private void reportInsufficient(PlaceResult result, LocalDate tradeDate, TradingAccount account, Strategy strategy) {
        if (result.insufficient().isEmpty()) return;
        try {
            if (strategy.type().capability().recordsRounds()) {
                reportDcaRejected(result.insufficient(), tradeDate, account, strategy);
                return;
            }
            // 방향별로 1건씩 — 일부 접수 여부도 같은 방향의 접수 주문이 있을 때만
            for (OrderDirection direction : OrderDirection.values()) {
                int failed = (int) result.insufficient().stream().filter(o -> o.direction() == direction).count();
                if (failed == 0) continue;
                eventPublisher.publishEvent(InsufficientBalanceEvent.brokerRejected(account.userId(), account.id(), account.nickname(),
                        strategy.ticker(), strategy.type(), failed,
                        result.placed().stream().anyMatch(o -> o.direction() == direction), direction));
            }
        } catch (Exception e) {
            reportInsufficientFailed("잔고 부족 알림 실패", account, strategy, e.getMessage(), e);
        }
    }

    // 증권사가 거절한 DCA 주문을 규칙마다 회차 skip으로 기록·알림한다 — 한 건의 기록 실패가 나머지 기록을 막지 않게 건별로 격리한다
    private void reportDcaRejected(List<Order> rejected, LocalDate tradeDate, TradingAccount account, Strategy strategy) {
        int unrecorded = 0; // 회차 skip 알림도 기록과 함께 나가므로 실패한 건수만큼 사용자가 모른다
        for (Order order : rejected) {
            if (!DcaRule.isDcaLeg(order.orderLeg())) continue;
            boolean sell = order.direction() == OrderDirection.SELL;
            try {
                dcaRecorder.recordOrderRejected(strategy, account, tradeDate, DcaRule.ruleKeyOf(order.orderLeg()),
                        order, sell ? DcaSkipReason.INSUFFICIENT_HOLDINGS : DcaSkipReason.INSUFFICIENT_BALANCE,
                        sell ? "증권사 판매 가능 수량 부족" : "증권사 주문 가능 금액 부족");
            } catch (Exception e) {
                unrecorded++;
                reportInsufficientFailed("DCA 거절 기록 실패", account, strategy, "orderId=" + order.id() + ", " + e.getMessage(), e);
            }
        }
        // 주문이 거절된 사실만이라도 한 번 알린다
        if (unrecorded > 0) {
            eventPublisher.publishEvent(new TradingProblemEvent(account.userId(), "증권사 주문 거절",
                    "[%s %s %s] 증권사의 주문 가능 금액이나 판매 가능 수량이 부족해 이번 DCA 주문 %d건이 거절됐습니다."
                            .formatted(account.nickname(), strategy.ticker(), strategy.type().getDescription(), unrecorded)));
        }
    }

    // 접수 거절의 관리자 이벤트는 이미 억제됐으므로 알림·기록까지 실패하면 아무도 모른다 — 관리자에게 알린다
    private void reportInsufficientFailed(String label, TradingAccount account, Strategy strategy, String detail, Exception e) {
        log.error("[accountId={}] {}: {}", account.id(), label, detail, e);
        eventPublisher.publishEvent(new TradingErrorEvent("[%s] %s %s %s — %s"
                .formatted(label, account.nickname(), strategy.ticker(), strategy.type(), detail)));
    }
}
