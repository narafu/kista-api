package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategy;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.OrderDirection;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

// 후보(커널 산출 PlannedOrder) 중 오늘자 기존(PLANNED/PLACED, 영속 Order) 주문과 동일 슬롯을 제외한다.
// 슬롯은 timing·direction·leg가 모두 같은 주문만 동일로 본다(leg 없는 과거 주문은 더 이상 생성되지 않는다). 이름이 달라진 같은 몫은 전략의 excludeCoveredBuys가 뺀다.
// TradingCandidatePlanner(실접수)·BuyOrderPriceCapper(보정 주문)·TradingPreviewService(미리보기)가 "이미 존재하는 주문" 판정 기준을 공유해
// 경로들이 어긋나지 않게 한다 — 어긋나면 이미 접수된 주문이 미리보기에서 다시 신규로 잡혀 이중 계산된다.
// package-private — application/service 패키지 전용
final class TradingOrderSlots {

    private record ConcreteSlot(OrderTiming timing, OrderDirection direction, String orderLeg) {
        static ConcreteSlot of(Order order) {
            return new ConcreteSlot(order.timing(), order.direction(), order.orderLeg());
        }
        static ConcreteSlot of(PlannedOrder order) {
            return new ConcreteSlot(order.timing(), order.direction(), order.orderLeg());
        }
    }

    private TradingOrderSlots() {
    }

    // 후보는 그 시점에 전략이 낼 전체 주문이어야 한다(재캡은 원장 예산으로 축소된 목록일 수 있다) — 같은 슬롯을 뺀 뒤, 가격이 달라져 leg 구성만 바뀐 몫은 전략이 덜어낸다
    static List<PlannedOrder> excludeExisting(CycleOrderStrategy strategy, List<PlannedOrder> candidates, List<Order> existingOrders) {
        List<PlannedOrder> missing = excludeSameSlots(candidates, existingOrders);
        if (missing.isEmpty() || existingOrders.isEmpty()) return missing;
        return strategy.excludeCoveredBuys(missing, candidates, existingOrders.stream().map(Order::toPlanned).toList());
    }

    // leg 완전 일치만 제외 — 이미 excludeExisting을 거쳐 줄어든 목록의 저장 직전 재확인용(전체 주문이 아니라 몫을 다시 계산할 수 없다)
    static List<PlannedOrder> excludeSameSlots(List<PlannedOrder> candidates, List<Order> existingOrders) {
        Set<ConcreteSlot> existingSlots = existingOrders.stream()
                .map(ConcreteSlot::of)
                .collect(Collectors.toSet());
        return candidates.stream()
                .filter(order -> !existingSlots.contains(ConcreteSlot.of(order)))
                .toList();
    }
}
