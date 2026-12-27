package com.kista.tradingcore.matching.domain.strategy;

import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.tradingcore.matching.domain.model.PrivacyPlan;
import com.kista.tradingcore.matching.domain.model.PlanState;
import com.kista.tradingcore.matching.domain.model.VrPosition;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.Optional;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.kernel.StrategyTicker;

// VR(밸류리밸런싱) 전략의 주문 계획 + capability 정책
// holdings=0에도 사이클 유지 — endsCycleOnLiquidation()=false
@Slf4j
@RequiredArgsConstructor
public class VrCycleOrderStrategy implements CycleOrderStrategy<VrInput> {

    private final VrStrategy vrStrategy;

    @Override
    public StrategyType cycleType() { return StrategyType.VR; }

    @Override
    public Class<VrInput> inputType() { return VrInput.class; }

    @Override
    public Optional<OrderPlan> plan(PlanCommon ctx, VrInput inputs) {
        // VrPosition 조립 — VrInput + AccountBalance 결합
        VrPosition position = new VrPosition(
                ctx.balance(),
                inputs.value(),
                inputs.bandWidth(),
                inputs.poolLimit(),
                inputs.poolUsed()
        );
        StrategyTicker ticker = ctx.ticker(); // 거래 종목 (strategy에서 결정)
        // referencePrice: bootstrap 매수의 캡 기준가(전일종가 대체 허용)
        List<PlannedOrder> orders = vrStrategy.buildOrders(position, ticker, inputs.referencePrice(), ctx.tradeDate());
        log.info("[accountId={}] VR 전략 계산: holdings={}, value={}, lowerBand={}, upperBand={}, orders={}",
                ctx.accountId(), position.holdings(), position.value(),
                position.lowerBand(), position.upperBand(), orders.size());
        // position을 OrderPlan.state에 실어 보낸다 — BuyOrderPriceCapper가 접수 전 VR BUY 재산정(capBuyOrders)에 재사용
        return Optional.of(new OrderPlan(position, orders));
    }

    @Override
    public BigDecimal minRequiredDeposit(BigDecimal price, PrivacyPlan privacyPlan, int divisionCount) {
        // VR은 최소 시드 가드 미적용 (poolLimit 기반 자체 제한 — poolLimit=0인 무일푼 개장 사이클은 라이브 pool()로 폴백, VrStrategy.governanceLimit 참고)
        return null;
    }

    @Override
    public List<PlannedOrder> capBuyOrders(List<PlannedOrder> buyOrders, BigDecimal cap, PlanState state,
                                            StrategyTicker ticker, LocalDate tradeDate) {
        if (!(state instanceof VrPosition vrPosition) || isVrBootstrapShaped(buyOrders)) return buyOrders;
        return vrStrategy.buildCappedBuyOrders(vrPosition, ticker, tradeDate, cap);
    }

    // poolLimit − poolUsed(예수금 이내) — 주문을 만들 때 쓴 잔여 예산과 같은 값
    @Override
    public Optional<BigDecimal> remainingCycleBuyLimit(PlanState state) {
        return state instanceof VrPosition vrPosition ? Optional.of(VrStrategy.remainingBudget(vrPosition)) : Optional.empty();
    }

    // 예산 축소 — 싼 단(꼬리)부터 덜어낸다. buildBuyLadder가 pool 예산 초과 시 m 증가 방향으로 break하는 것과 같아
    // "예산이 budget이었다면 사다리가 냈을 결과"를 재현할 뿐 공식은 바뀌지 않는다. 캡 병합 단(1주 rung N개 묶음)은
    // rung 단위로 수량을 줄인다 — 단 통째 제외면 갭다운 시 결과가 비어 캡 없는 원본 사다리가 접수된다
    // bootstrap(LOC 1건)도 같은 규칙으로 floor(예산 ÷ 주문가)주로 줄인다 — 원장 예산이 조금 모자라 첫 매수가 통째로 빠지지 않게(2026-12-26 결정, decisions.md)
    @Override
    public List<PlannedOrder> fitBuysToBudget(List<PlannedOrder> buyOrders, BigDecimal budget) {
        List<PlannedOrder> fitted = new ArrayList<>();
        BigDecimal remaining = budget;
        for (PlannedOrder order : buyOrders) {
            int affordable = remaining.divide(order.price(), 0, RoundingMode.DOWN).intValue();
            if (affordable >= order.quantity()) {
                fitted.add(order);
                remaining = remaining.subtract(order.price().multiply(BigDecimal.valueOf(order.quantity())));
                continue;
            }
            if (affordable > 0) fitted.add(order.withQuantity(affordable));
            break;
        }
        return fitted;
    }

    // 단 번호는 캡 병합에 따라 밀리므로 leg가 겹치지 않는 단(missing)에도 총수량 상한을 건다 — 이번 사다리 수량에서 이미 저장된 수량을 뺀 만큼만 비싼 단부터 낸다
    @Override
    public List<PlannedOrder> excludeCoveredBuys(List<PlannedOrder> missing, List<PlannedOrder> candidates, List<PlannedOrder> existing,
                                                   PlanState state) {
        if (!(state instanceof VrPosition vrPosition)) return missing;
        Set<OrderTiming> timings = candidates.stream().filter(VrCycleOrderStrategy::isBuy).map(PlannedOrder::timing).collect(Collectors.toSet());
        int remaining = AccountBalance.buyQuantity(candidates)
                - AccountBalance.buyQuantity(existing.stream().filter(order -> timings.contains(order.timing())).toList()); // 사다리와 bootstrap은 시점이 다른 별개 매수
        // 캡이 달라진 사다리는 수량 상한만으로 사이클 매수 한도를 넘을 수 있어 저장된 매수 금액을 뺀 잔여 한도로도 제한한다
        // 부분 체결 뒤 취소한 단은 poolUsed와 겹쳐 두 번 빠진다 — 덜 사는 쪽이라 그대로 둔다
        BigDecimal budget = VrStrategy.remainingBudget(vrPosition).subtract(AccountBalance.buyTotal(existing));
        List<PlannedOrder> result = new ArrayList<>();
        for (PlannedOrder order : missing) {
            if (!isBuy(order)) {
                result.add(order);
                continue;
            }
            int affordable = budget.max(BigDecimal.ZERO).divide(order.price(), 0, RoundingMode.DOWN).intValue();
            int quantity = Math.min(order.quantity(), Math.min(remaining, affordable));
            if (quantity <= 0) continue;
            result.add(order.withQuantity(quantity));
            remaining -= quantity;
            budget = budget.subtract(order.price().multiply(BigDecimal.valueOf(quantity)));
        }
        return result;
    }

    private static boolean isBuy(PlannedOrder order) {
        return order.direction() == OrderDirection.BUY;
    }

    @Override
    public boolean needsCapCheck(PlanState state) {
        return state instanceof VrPosition;
    }

    // VR bootstrap 주문(LOC+AT_CLOSE)은 사다리 재산정 대상이 아니다 — BuyOrderPriceCapper에서 이동.
    // VrStrategy.buildOrders()는 보유 0에서 bootstrap으로 가면 그 주문만 반환하지만, 보유가 있는데 사다리 첫 단조차 예산 초과인 상태에서는
    // bootstrap BUY(LOC+AT_CLOSE)와 정상 매도 사다리(LIMIT+AT_OPEN)가 같은 배치에 섞여 반환될 수 있다.
    // 사다리 매수는 항상 LIMIT+AT_OPEN이므로, BUY 중 하나라도 LOC이면 이번 배치의 매수가 bootstrap이라는 뜻이다.
    private static boolean isVrBootstrapShaped(List<PlannedOrder> buyOrders) {
        return buyOrders.stream().anyMatch(o -> o.orderType() == com.kista.shared.kernel.OrderType.LOC);
    }
}
