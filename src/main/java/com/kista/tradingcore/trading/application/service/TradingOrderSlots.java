package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.matching.domain.model.PlanState;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategy;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.StrategyType;
import lombok.extern.slf4j.Slf4j;

import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import java.util.stream.Stream;

// 후보(커널 산출 PlannedOrder) 중 오늘자 기존(PLANNED/PLACED, 영속 Order) 주문과 동일 슬롯을 제외한다.
// 슬롯은 timing·direction·leg가 모두 같은 주문만 동일로 본다(leg 없는 과거 주문은 더 이상 생성되지 않는다). 이름이 달라진 같은 몫은 creatable이 전략별로 거른다.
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

    // 다시 계산한 전체 주문 중 새로 만들 주문 — 배치·접수 직전 재캡·미리보기 공용. candidates는 그 시점에 전략이 낼 전체 주문이다(재캡은 원장 예산으로 보정·싼 단이 빠졌을 수 있다)
    // INFINITE: 마감 주문 구성이 달라졌으면 마감 후보를 모두 버린다(conflictsWithExisting). VR: 단 번호가 밀린 몫을 덜어낸다(excludeCoveredBuys)
    // 이미 걸러진 부분 목록에는 쓰지 않는다(빠진 leg를 구성 변경으로 오인한다) — 그때는 excludeSameSlots
    static List<PlannedOrder> creatable(CycleOrderStrategy<?> strategy, List<PlannedOrder> candidates, List<Order> existingOrders,
                                        PlanState state) {
        if (conflicts(strategy, candidates, existingOrders)) {
            log.info("[accountId={}] 오늘 주문과 재계산 결과의 구성이 달라 마감 주문을 새로 만들지 않습니다 — 기존 {}건 유지",
                    existingOrders.getFirst().accountId(), existingOrders.size());
            return excludeSameSlots(candidates.stream().filter(order -> order.timing() != OrderTiming.AT_CLOSE).toList(), existingOrders);
        }
        List<PlannedOrder> missing = excludeSameSlots(candidates, existingOrders);
        if (missing.isEmpty() || existingOrders.isEmpty()) return missing;
        return strategy.excludeCoveredBuys(missing, candidates, existingOrders.stream().map(Order::toPlanned).toList(), state);
    }

    // 재계산한 주문 구성이 기존 주문과 달라 함께 낼 수 없는지 — 재캡은 원본을 취소하기 전에 먼저 본다
    static boolean conflicts(CycleOrderStrategy<?> strategy, List<PlannedOrder> candidates, List<Order> existingOrders) {
        return strategy.conflictsWithExisting(candidates, existingOrders.stream().map(Order::toPlanned).toList());
    }

    // 사다리 매수(VR)는 접수 뒤 취소된 단도 이미 낸 몫으로 본다 — 사용자가 취소한 단을 재실행·재캡이 되살리지 않게 한다
    // 같은 시점의 열린 매수가 하나도 없으면(정지·일괄 취소 뒤 재개) 취소 단을 빼지 않아 재실행이 사다리를 새로 낸다
    // 정지 때 이미 체결됐거나 취소에 실패한 단은 PLACED로 남아 열린 매수로 보인다 — 개별 취소와 구분할 수 없어 그날은 더 내지 않는다(과소 매수 쪽)
    // cancelledBuys: 같은 날 증권사 접수 뒤 취소된 BUY — 사다리 전략만 조회한다
    static List<Order> withCancelledRungs(StrategyType type, List<Order> openOrders, Supplier<List<Order>> cancelledBuys) {
        if (!type.capability().buysFormLadder()) return openOrders;
        Set<OrderTiming> openTimings = openOrders.stream()
                .filter(o -> o.direction() == OrderDirection.BUY).map(Order::timing).collect(Collectors.toSet());
        if (openTimings.isEmpty()) return openOrders;
        return Stream.concat(openOrders.stream(), cancelledBuys.get().stream().filter(o -> openTimings.contains(o.timing()))).toList();
    }

    // leg 완전 일치만 제외 — creatable을 거쳐 줄어든 목록의 저장 직전 재확인에도 쓴다(전체 주문이 아니라 구성·몫을 다시 판정할 수 없다)
    static List<PlannedOrder> excludeSameSlots(List<PlannedOrder> candidates, List<Order> existingOrders) {
        Set<ConcreteSlot> existingSlots = existingOrders.stream()
                .map(ConcreteSlot::of)
                .collect(Collectors.toSet());
        return candidates.stream()
                .filter(order -> !existingSlots.contains(ConcreteSlot.of(order)))
                .toList();
    }
}
