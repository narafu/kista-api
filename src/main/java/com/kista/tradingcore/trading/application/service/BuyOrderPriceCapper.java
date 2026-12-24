package com.kista.tradingcore.trading.application.service;
import com.kista.tradingcore.trading.application.service.support.TradingOrderPlanner;

import com.kista.tradingcore.trading.domain.model.TradingAccount;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.model.PlanState;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.InfiniteStrategy;
import com.kista.tradingcore.matching.domain.strategy.PriceCapPolicy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static com.kista.shared.kernel.OrderDirection.BUY;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.StrategyType;

// BUY PLANNED 가격이 캡(PriceCapPolicy) 초과 시 — 전략별 CycleOrderStrategy.capBuyOrders()에 위임해 가격 캡 적용 후 재저장
// 가격 캡 재산정 공식(unitAmount/2/averagePrice, (unitAmount-averagePrice·q1)/referencePrice, 보정 주문 등)은 InfiniteStrategy.buildCappedBuyOrders 참고
// capIfNeeded는 브로커 호출 없이 DB만 다루므로 @Transactional 허용 (constraints.md 외부 호출 금지 규칙과 무충돌)
// — 사이클 row lock(StrategyCycleStore.lockForUpdate)으로 동시 호출을 직렬화해 read-cancel-write 경합에 의한 부분 저장을 방지한다
@Component
@RequiredArgsConstructor
@Slf4j
class BuyOrderPriceCapper {

    private final OrderStore orderStore;
    private final TradingOrderPlanner orderPlanner;
    private final CycleOrderStrategies cycleOrderStrategies;
    private final StrategyCycleStore strategyCycleStore;

    // 신규 후보의 최종 BUY를 allocator 입력 전에 계산하며 영속화는 수행하지 않는다
    // ticker: VR 전용 — VrPosition은 ticker를 보유하지 않아 별도 전달 필요
    List<PlannedOrder> prepareForAllocation(List<PlannedOrder> orders, BigDecimal currentPrice, PlanState planState,
                                     StrategyTicker ticker,
                                     StrategyType type, LocalDate tradeDate) {
        if (currentPrice == null) return orders;
        BigDecimal cap = PriceCapPolicy.capFor(currentPrice);
        List<PlannedOrder> buyOrders = orders.stream().filter(order -> order.direction() == BUY).toList();
        if (buyOrders.stream().noneMatch(order -> order.price().compareTo(cap) > 0)) return orders;

        List<PlannedOrder> cappedBuys = cycleOrderStrategies.of(type).capBuyOrders(buyOrders, cap, planState, ticker, tradeDate);
        return PriceCapPolicy.replaceBuysPreservingOrder(orders, cappedBuys);
    }

    // 전략별 BUY 가격 캡 진입점 단일화 — capability().capsIndividualOrders()로 DB 행 단위 취소·재저장 방식을 결정한다.
    // capIfNeeded는 @Transactional이라 needsCapCheck() 가드는 TradingOrderExecutor.applyCap에서 미리 걸러
    // 스킵 케이스마다 빈 트랜잭션이 열리지 않도록 한다.
    // cycleLedgerBudget: 사이클 원장 잔여(원장 − 같은 날 PLANNED·SUBMITTING·PLACED BUY 합계, 자기 스코프 원본 포함 차감 후),
    // null이면 아직 미조회 — 자기 스코프 원본 BUY 합계를 더해 쓴다
    // 반환 true = 재캡이 BUY 총액을 늘려 원장 예산이 필요함(아무것도 반영하지 않음) — 호출부가 예산을 구해 다시 호출한다
    // 총액이 늘지 않는 재캡은 기존 승인 범위 안이라 예산 없이 반영한다
    @Transactional
    boolean capIfNeeded(StrategyType type, boolean atOpen, LocalDate date, TradingAccount account, UUID strategyCycleId,
                        BigDecimal currentPrice, PlanState planState, StrategyTicker ticker,
                        BigDecimal cycleLedgerBudget) {
        strategyCycleStore.lockForUpdate(strategyCycleId); // 동일 사이클 동시 보정 직렬화
        List<Order> buyOrders = loadBuyOrders(strategyCycleId, date, atOpen);
        if (buyOrders.isEmpty()) return false;

        BigDecimal cap = PriceCapPolicy.capFor(currentPrice);
        List<PlannedOrder> plannedBuyOrders = buyOrders.stream().map(Order::toPlanned).toList();
        if (plannedBuyOrders.stream().noneMatch(o -> o.price().compareTo(cap) > 0)) return false;

        CycleOrderStrategy<?> strategy = cycleOrderStrategies.of(type);
        List<PlannedOrder> corrected = strategy.capBuyOrders(plannedBuyOrders, cap, planState, ticker, date);

        // 매수를 다시 만들 수 없으면 남은 주문의 leg·수량은 두고 가격만 낮춘다(총액이 늘지 않아 예산 확인 불필요)
        List<Order> alreadyActive = findActiveExcept(strategyCycleId, date, buyOrders);
        if (cannotRebuild(type, strategy, strategyCycleId, date, buyOrders, corrected, alreadyActive)) {
            applyIndividualCap(account, strategyCycleId, buyOrders, plannedBuyOrders, PriceCapPolicy.capPrices(plannedBuyOrders, cap), cap);
            return false;
        }

        BigDecimal originalTotal = AccountBalance.buyTotal(plannedBuyOrders);
        if (AccountBalance.buyTotal(corrected).compareTo(originalTotal) > 0) {
            if (cycleLedgerBudget == null) return true;
            corrected = fitToBudget(account, strategy, corrected, cycleLedgerBudget.add(originalTotal));
            if (corrected == null) return false; // 원본 PLANNED 유지
        }

        if (type.capability().capsIndividualOrders()) {
            applyIndividualCap(account, strategyCycleId, buyOrders, plannedBuyOrders, corrected, cap);
        } else {
            applyBatchCap(account, strategyCycleId, strategy, buyOrders, plannedBuyOrders, corrected, alreadyActive, planState);
        }
        return false;
    }

    // 매수를 취소하고 다시 만들 수 없는 재캡인지 — VR은 일부 단이 접수된 뒤, INFINITE는 접수된 주문과 구성이 다르거나 재산정 근거인 기본 매수 없이 보정만 남았을 때
    private boolean cannotRebuild(StrategyType type, CycleOrderStrategy<?> strategy, UUID strategyCycleId, LocalDate date,
                                  List<Order> buyOrders, List<PlannedOrder> corrected, List<Order> alreadyActive) {
        return type.capability().buysFormLadder() && hasSubmittedRung(strategyCycleId, date, buyOrders, alreadyActive)
                || buyOrders.stream().allMatch(o -> InfiniteStrategy.isCorrectionLeg(o.orderLeg()))
                || TradingOrderSlots.conflicts(strategy, corrected, alreadyActive);
    }

    // 재캡 대상과 같은 접수 시점에 이미 접수된 사다리 단이 있는지 — 접수 뒤 취소한 단도 센다
    private boolean hasSubmittedRung(UUID strategyCycleId, LocalDate date, List<Order> buyOrders, List<Order> alreadyActive) {
        Set<OrderTiming> timings = buyOrders.stream().map(Order::timing).collect(Collectors.toSet());
        return Stream.concat(alreadyActive.stream(),
                        orderStore.findCancelledByCycleAndDate(strategyCycleId, date).stream().filter(Order::isBrokerSubmitted))
                .anyMatch(o -> o.direction() == BUY && timings.contains(o.timing()));
    }

    // 재캡 대상을 뺀 오늘 살아 있는 주문
    private List<Order> findActiveExcept(UUID strategyCycleId, LocalDate date, List<Order> buyOrders) {
        Set<UUID> targetIds = buyOrders.stream().map(Order::id).collect(Collectors.toSet());
        return orderStore.findPlannedOrPlacedByCycleAndDate(strategyCycleId, date).stream()
                .filter(o -> !targetIds.contains(o.id())).toList();
    }

    // 재캡 결과를 원장 예산(자기 스코프 원본 BUY를 되돌린 금액)에 맞춘다 — 전략 원장 초과 방지
    // 축소(INFINITE=보정 생략, VR=싼 단부터 rung 절단)로도 못 담으면 null — 기존 PLANNED 원본을 그대로 둔다(base 공식은 불변)
    // PRIVACY는 캡이 가격만 내려 총액이 늘지 않으므로 여기 오지 않는다
    private List<PlannedOrder> fitToBudget(TradingAccount account, CycleOrderStrategy<?> strategy,
                                           List<PlannedOrder> corrected, BigDecimal budget) {
        if (AccountBalance.buyTotal(corrected).compareTo(budget) <= 0) return corrected;
        List<PlannedOrder> fitted = strategy.fitBuysToBudget(corrected, budget);
        if (!fitted.isEmpty() && AccountBalance.buyTotal(fitted).compareTo(budget) <= 0) {
            log.info("[accountId={}] BUY 재캡 원장 예산 내 축소: budget={}, orders {}->{}건",
                    account.id(), budget, corrected.size(), fitted.size());
            return fitted;
        }
        log.warn("[accountId={}] BUY 재캡이 원장 예산 초과 — 재캡 생략, 기존 PLANNED 유지: budget={}, required={}",
                account.id(), budget, AccountBalance.buyTotal(corrected));
        return null;
    }

    // PRIVACY와 다시 만들 수 없는(cannotRebuild) VR·INFINITE 전용 — 값이 바뀐 행만 취소·재저장(변하지 않은 행은 DB에 그대로 둔다)
    // 개별 취소는 원본·재산정 목록이 같은 개수·순서라는 전제 위에서만 안전하다(두 경로 모두
    // PriceCapPolicy.capPrices의 단순 가격 치환이라 개수·순서를 바꾸지 않는다) — 위반 시 조용히 잘못된 행을 취소하는 대신 즉시 실패시킨다
    private void applyIndividualCap(TradingAccount account, UUID strategyCycleId, List<Order> buyOrders,
                                    List<PlannedOrder> plannedBuyOrders, List<PlannedOrder> corrected, BigDecimal cap) {
        if (corrected.size() != plannedBuyOrders.size()) {
            throw new IllegalStateException("개별 취소 대상 개수가 보정 전 %d건, 보정 후 %d건으로 달라 보정을 중단합니다."
                    .formatted(plannedBuyOrders.size(), corrected.size()));
        }
        List<PlannedOrder> changed = new ArrayList<>();
        for (int i = 0; i < buyOrders.size(); i++) {
            if (!plannedBuyOrders.get(i).equals(corrected.get(i))) {
                orderStore.cancelPlanned(buyOrders.get(i).id()); // PLANNED일 때만 — 사용자가 취소한 주문을 보정분으로 되살리지 않는다
                changed.add(corrected.get(i));
            }
        }
        if (changed.isEmpty()) return;
        log.info("[accountId={}] BUY 가격 보정 필요 — cap={}, 개별 보정 주문: {}", account.id(), cap, describePlannedOrders(changed));
        orderPlanner.savePlannedOrders(changed, account, strategyCycleId);
        log.info("[accountId={}] BUY 가격 보정 완료(개별)", account.id());
    }

    // INFINITE/VR 전용 — 사다리 전체를 취소하고 재산정 결과 전체를 재저장(개별 행 대응이 무의미)
    private void applyBatchCap(TradingAccount account, UUID strategyCycleId, CycleOrderStrategy<?> strategy, List<Order> buyOrders,
                               List<PlannedOrder> plannedBuyOrders, List<PlannedOrder> corrected,
                               List<Order> alreadyActive, PlanState planState) {
        if (plannedBuyOrders.equals(corrected)) return; // 예: VR bootstrap — 캡 재산정 대상 아님
        log.info("[accountId={}] BUY 가격 보정 필요 — 원래 주문: {}", account.id(), describePlannedOrders(plannedBuyOrders));
        buyOrders.forEach(o -> orderStore.cancelPlanned(o.id())); // 하나라도 그 사이 취소됐으면 경합 예외로 재캡 전체 롤백
        if (corrected.isEmpty()) {
            log.warn("[accountId={}] 보정 후 BUY 주문 없음 — 매수 제외", account.id());
            return;
        }
        // 이미 PLACED/SUBMITTING인 leg(예: 접수 도중 인터럽트 후 재개 시 PLACED된 평단가 매수①)는 재생성분에서 제외 — 이중 매수 방지
        corrected = TradingOrderSlots.creatable(strategy, corrected, alreadyActive, planState);
        if (corrected.isEmpty()) {
            log.warn("[accountId={}] 보정 주문이 모두 기존 주문과 겹침 — 취소한 {}건을 다시 만들지 않음", account.id(), buyOrders.size());
            return;
        }
        orderPlanner.savePlannedOrders(corrected, account, strategyCycleId);
        log.info("[accountId={}] BUY 가격 보정 완료(전체) — 보정 주문: {}", account.id(), describePlannedOrders(corrected));
    }

    // 스코프별 PLANNED BUY 조회 — atOpenOnly=false면 사이클+거래일 전체 PLANNED(AT_CLOSE 접수 경로 기존 계약 유지),
    // true면 findAtOpenPlannedByCycleAndDate로 AT_OPEN PLANNED만 조회(개장 접수 경로가 동일 사이클의 AT_CLOSE PLANNED를 건드리지 않도록)
    private List<Order> loadBuyOrders(UUID strategyCycleId, LocalDate tradeDate, boolean atOpenOnly) {
        List<Order> planned = atOpenOnly
                ? orderStore.findAtOpenPlannedByCycleAndDate(strategyCycleId, tradeDate)
                : orderStore.findPlannedByCycleAndDate(strategyCycleId, tradeDate);
        return planned.stream().filter(o -> o.direction() == BUY).toList();
    }

    private static String describePlannedOrders(List<PlannedOrder> orders) {
        return orders.stream().map(o -> o.price() + "×" + o.quantity()).toList().toString();
    }
}
