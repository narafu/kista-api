package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.model.PlanState;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.PriceCapPolicy;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.adapter.out.persistence.TradingBatchRunStore;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

// 전략 자기 원장(cycle_position.deposit) 기준 BUY 상한 — 계좌 단위 예산 배정(live 잔고 조회)을 대체하는 순수 계산
@Component
@RequiredArgsConstructor
class StrategyLedgerBudget {

    private final CyclePositionStore cyclePositionStore;
    private final OrderStore orderStore;
    private final TradingBatchRunStore batchRunStore;
    private final CycleOrderStrategies cycleOrderStrategies;

    // 원장 적용 결과 — orders: SELL 그대로 + BUY(원본·축소안·제거), requiredBuyUsd: 원본 BUY 총액
    record LedgerFit(List<PlannedOrder> orders, BigDecimal requiredBuyUsd, boolean trimmed, boolean rejected) {}

    // 사이클의 신규 BUY 가용 한도 — 최신 원장(첫 거래일처럼 포지션이 없으면 시작 금액)에서 같은 날 저장된 BUY(PLANNED·SUBMITTING·PLACED)와 리포트 전 취소 BUY의 보류 체결분을 한 번만 뺀다
    BigDecimal remaining(StrategyCycle cycle, LocalDate tradeDate) {
        return remaining(cycle, cyclePositionStore.findLatestOne(cycle.id()),
                orderStore.findPlannedOrPlacedByCycleAndDate(cycle.id(), tradeDate),
                unreportedCancelledBuys(cycle, tradeDate));
    }

    // 배치 저장 직전용 — 원장 잔여에 사이클 매수 한도(withinCycleLimit)까지 적용한 신규 BUY 가용 한도
    BigDecimal remainingWithinCycleLimit(StrategyCycle cycle, LocalDate tradeDate, StrategyType type, PlanState state) {
        List<Order> sameDayOrders = orderStore.findPlannedOrPlacedByCycleAndDate(cycle.id(), tradeDate);
        List<Order> unreportedCancelled = unreportedCancelledBuys(cycle, tradeDate);
        BigDecimal remaining = remaining(cycle, cyclePositionStore.findLatestOne(cycle.id()), sameDayOrders, unreportedCancelled);
        return withinCycleLimit(cycleOrderStrategies.of(type), state, remaining, sameDayOrders, unreportedCancelled);
    }

    // 체결량을 모르는 취소 BUY는 사이클 매수 사용액(VR poolUsed)에 빠져 있다 — 주문 금액 전체가 체결됐다고 보고 사이클 한도에서도 뺀다
    // 모르는 취소분이 없으면 주문이 이미 한도 안에서 만들어졌으므로 원장 잔여 그대로다. 미리보기도 같은 함수를 쓴다
    static BigDecimal withinCycleLimit(CycleOrderStrategy<?> strategy, PlanState state, BigDecimal remaining,
                                       List<Order> sameDayOrders, List<Order> unreportedCancelled) {
        BigDecimal unknownFill = unreportedCancelled.stream()
                .filter(o -> o.filledQuantity() == null)
                .map(Order::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (unknownFill.signum() == 0) return remaining;
        return strategy.remainingCycleBuyLimit(state)
                .map(limit -> remaining.min(limit.subtract(committedBuys(sameDayOrders)).subtract(unknownFill).max(BigDecimal.ZERO)))
                .orElse(remaining);
    }

    private static BigDecimal committedBuys(List<Order> sameDayOrders) {
        return sameDayOrders.stream()
                .filter(o -> o.direction() == OrderDirection.BUY)
                .map(Order::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    // 이미 조회한 최신 포지션·같은 날 PLANNED/SUBMITTING/PLACED 주문·리포트 전 취소 BUY(unreportedCancelledBuys)로 계산하는 순수 버전 — 미리보기·인출이 미리 모은 목록을 넘긴다(미리보기의 취소 목록은 전략당 조회), 공식은 여기 한 곳
    BigDecimal remaining(StrategyCycle cycle, Optional<CyclePosition> latest, List<Order> sameDayOrders, List<Order> unreportedCancelled) {
        BigDecimal ledger = latest.map(CyclePosition::deposit).orElse(cycle.startAmount());
        if (ledger == null) ledger = BigDecimal.ZERO;
        return ledger.subtract(committedBuys(sameDayOrders)).subtract(pendingCancelledFill(unreportedCancelled));
    }

    // 여러 거래일에 걸친 가용 예수금 — 인출·시드 수정은 오늘 마감 전 주문과 미리 저장된 다음 거래일 주문을 모두 본다
    BigDecimal remaining(StrategyCycle cycle, CyclePosition latest, List<LocalDate> dates) {
        return remaining(cycle, Optional.of(latest),
                dates.stream().flatMap(date -> orderStore.findPlannedOrPlacedByCycleAndDate(cycle.id(), date).stream()).toList(),
                dates.stream().flatMap(date -> unreportedCancelledBuys(cycle, date).stream()).toList());
    }

    // 마감 리포트 전 거래일의 취소 BUY(증권사 접수분, 레그 확인된 것) — 리포트 후엔 체결분이 이미 장부에 반영돼 빈 목록
    List<Order> unreportedCancelledBuys(StrategyCycle cycle, LocalDate tradeDate) {
        if (batchRunStore.isReported(tradeDate, cycle.strategyId())) return List.of();
        return orderStore.findCancelledByCycleAndDate(cycle.id(), tradeDate).stream()
                .filter(o -> o.direction() == OrderDirection.BUY && o.isBrokerSubmitted())
                .toList();
    }

    // 주식 인출·DCA 매도 가능 수량 — 장부 보유 − 체결 전 SELL 약정 수량 − 리포트 전 취소 SELL의 보류 체결 수량(모름이면 주문 수량 전체를 상한으로)
    // 체결 전 SELL이 장부 보유분을 이미 쓰기로 했으므로, 인출로 보유를 줄이면 체결 후 보유가 음수가 된다
    static BigDecimal withdrawableShares(BigDecimal holdings, List<Order> sameDayOrders, List<Order> unreportedCancelledSells) {
        BigDecimal reserved = sameDayOrders.stream()
                .filter(o -> o.direction() == OrderDirection.SELL)
                .map(Order::quantity)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal pendingFilled = unreportedCancelledSells.stream()
                .map(o -> o.filledQuantity() == null ? o.quantity() : o.filledQuantity())
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return holdings.subtract(reserved).subtract(pendingFilled);
    }

    // 신규 SELL 합계가 지금 팔 수 있는 수량을 넘는지 — 최신 원장 보유에서 이미 낸 SELL과 같은 날 취소한 SELL의 체결분(리포트 전이라 원장에 남아 있다)을 뺀 수량과 비교한다
    // 넘는 경우: 개장 매도 접수 뒤 주식 인출·수동 보정(계획 앞뒤 무관), 부분 체결 뒤 취소하고 재실행
    boolean sellsExceedAvailable(StrategyCycle cycle, LocalDate tradeDate, List<PlannedOrder> orders) {
        int sellTotal = orders.stream().filter(o -> o.direction() == OrderDirection.SELL).mapToInt(PlannedOrder::quantity).sum();
        if (sellTotal == 0) return false;
        BigDecimal holdings = cyclePositionStore.findLatestOne(cycle.id()).map(CyclePosition::holdings).orElse(BigDecimal.ZERO);
        // 열린 주문을 먼저 읽는다 — 두 조회 사이에 취소된 주문이 양쪽에서 빠지지 않고 겹쳐 잡히게(덜 파는 쪽)
        List<Order> openOrders = orderStore.findPlannedOrPlacedByCycleAndDate(cycle.id(), tradeDate);
        BigDecimal available = withdrawableShares(holdings, openOrders, unreportedCancelledSells(cycle, tradeDate));
        return BigDecimal.valueOf(sellTotal).compareTo(available) > 0;
    }

    // 미리보기용 — 배치가 저장 직전에 뺄 신규 SELL 수량. 배치는 개장·마감을 따로 저장하므로 접수 시점별로 각각 가용 수량(withdrawableShares)과 비교한다
    // 신규 개장분을 마감 판정에서 빼지 않는다 — 접수됐으면 이미 가용 수량에서 빠졌고, 장중에 취소한 개장 매도는 다시 나가지 않는다
    static int droppedSellQuantity(List<PlannedOrder> orders, BigDecimal available) {
        int dropped = 0;
        for (OrderTiming timing : List.of(OrderTiming.AT_OPEN, OrderTiming.AT_CLOSE)) {
            int sellTotal = orders.stream()
                    .filter(o -> o.direction() == OrderDirection.SELL && o.timing() == timing)
                    .mapToInt(PlannedOrder::quantity).sum();
            if (BigDecimal.valueOf(sellTotal).compareTo(available) > 0) dropped += sellTotal;
        }
        return dropped;
    }

    // 마감 리포트 전 거래일의 취소 SELL(증권사 접수분) — 체결분이 아직 장부 보유에서 빠지지 않았다. 리포트 후엔 빈 목록
    List<Order> unreportedCancelledSells(StrategyCycle cycle, LocalDate tradeDate) {
        if (batchRunStore.isReported(tradeDate, cycle.strategyId())) return List.of();
        return orderStore.findCancelledByCycleAndDate(cycle.id(), tradeDate).stream()
                .filter(o -> o.direction() == OrderDirection.SELL && o.isBrokerSubmitted())
                .toList();
    }

    // 보류 체결분 — 체결량 기록이 있으면 체결 금액, 모름(null, 체결 조회 실패)이면 주문 금액 전체를 상한으로 본다
    BigDecimal pendingCancelledFill(List<Order> unreportedCancelled) {
        return unreportedCancelled.stream()
                .map(o -> o.filledQuantity() == null
                        ? o.amount()
                        : o.filledPrice() == null ? BigDecimal.ZERO : o.filledQuantity().multiply(o.filledPrice()))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    // BUY 총액이 budget을 넘으면 전략 축소안(1회)을 시도하고, 그래도 넘으면 BUY 전체를 제거(SELL 유지)한다
    LedgerFit fit(StrategyType type, List<PlannedOrder> orders, BigDecimal budget) {
        CycleOrderStrategy<?> strategy = cycleOrderStrategies.of(type);
        BigDecimal required = AccountBalance.buyTotal(orders);
        if (required.compareTo(budget) <= 0) {
            return new LedgerFit(orders, required, false, false);
        }
        List<PlannedOrder> buys = orders.stream().filter(o -> o.direction() == OrderDirection.BUY).toList();
        List<PlannedOrder> fitted = strategy.fitBuysToBudget(buys, budget);
        if (!fitted.isEmpty() && AccountBalance.buyTotal(fitted).compareTo(budget) <= 0) {
            return new LedgerFit(PriceCapPolicy.replaceBuysPreservingOrder(orders, fitted), required, true, false);
        }
        return new LedgerFit(PriceCapPolicy.replaceBuysPreservingOrder(orders, List.of()), required, false, true);
    }
}
