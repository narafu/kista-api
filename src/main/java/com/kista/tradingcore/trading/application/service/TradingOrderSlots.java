package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategy;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.OrderDirection;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

// 후보(커널 산출 PlannedOrder) 중 오늘자 기존(PLANNED/PLACED, 영속 Order) 주문과 동일 슬롯을 제외한다.
// 슬롯은 timing·direction·leg가 모두 같은 주문만 동일로 본다(leg 없는 과거 주문은 더 이상 생성되지 않는다).
// TradingCandidatePlanner(실접수)·BuyOrderPriceCapper(보정 주문)·TradingPreviewService(미리보기)가 "이미 존재하는 주문" 판정 기준을 공유해
// 경로들이 어긋나지 않게 한다 — 어긋나면 이미 접수된 주문이 미리보기에서 다시 신규로 잡혀 이중 계산된다.
// package-private — application/service 패키지 전용
@Slf4j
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

    // 다시 계산한 전체 주문중 새로 만들 주문 — 구성이 달라졌으면 마감 후보를 모두 버려 이중 접수를 막고, 아니면 빈 슬롯만 남긴다
    // 이미 걸러진 부분 목록에는 쓰지 않는다(빠진 leg를 구성 변경으로 오인한다) — 그때는 excludeExisting
    static List<PlannedOrder> creatable(CycleOrderStrategy<?> strategy, List<PlannedOrder> candidates, List<Order> existingOrders) {
        if (conflicts(strategy, candidates, existingOrders)) {
            log.info("[accountId={}] 오늘 주문과 재계산 결과의 구성이 달라 마감 주문을 새로 만들지 않습니다 — 기존 {}건 유지",
                    existingOrders.getFirst().accountId(), existingOrders.size());
            return excludeExisting(candidates.stream().filter(order -> order.timing() != OrderTiming.AT_CLOSE).toList(), existingOrders);
        }
        return excludeExisting(candidates, existingOrders);
    }

    // 재계산한 주문 구성이 기존 주문과 달라 함께 낼 수 없는지 — 재캡은 원본을 취소하기 전에 먼저 본다
    static boolean conflicts(CycleOrderStrategy<?> strategy, List<PlannedOrder> candidates, List<Order> existingOrders) {
        return strategy.conflictsWithExisting(candidates, existingOrders.stream().map(Order::toPlanned).toList());
    }

    static List<PlannedOrder> excludeExisting(List<PlannedOrder> candidates, List<Order> existingOrders) {
        Set<ConcreteSlot> existingSlots = existingOrders.stream()
                .map(ConcreteSlot::of)
                .collect(Collectors.toSet());
        return candidates.stream()
                .filter(order -> !existingSlots.contains(ConcreteSlot.of(order)))
                .toList();
    }
}
