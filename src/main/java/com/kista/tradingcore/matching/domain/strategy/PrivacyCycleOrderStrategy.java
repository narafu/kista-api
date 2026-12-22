package com.kista.tradingcore.matching.domain.strategy;

import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.tradingcore.matching.domain.model.PrivacyPlan;
import com.kista.tradingcore.matching.domain.model.PlanState;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static java.math.RoundingMode.HALF_UP;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.kernel.StrategyTicker;

// PRIVACY 전략의 주문 계획 + 최소금액 정책
// 기존 TradingOrderPlanner.calcPrivacy + CycleRotationService.resolveMinRequired(PRIVACY) 이전
@Slf4j
@RequiredArgsConstructor
public class PrivacyCycleOrderStrategy implements CycleOrderStrategy<PrivacyInput> {

    private final PrivacyStrategy privacyStrategy;

    @Override
    public StrategyType cycleType() { return StrategyType.PRIVACY; }

    @Override
    public Class<PrivacyInput> inputType() { return PrivacyInput.class; }

    @Override
    public Optional<OrderPlan> plan(PlanCommon ctx, PrivacyInput inputs) {
        // 기준매매표 없으면 전략 차원 skip — 서비스는 OrderPlan absent로 skip 처리
        if (inputs.privacyPlan() == null) {
            log.warn("[PRIVACY] 기준 매매표 미수신 — 매매 건너뜀: [accountId={}]", ctx.accountId());
            return Optional.empty();
        }
        // 배수 산출용 평가가(전일종가 등)는 PrivacyInput에서 수신
        List<PlannedOrder> orders = privacyStrategy.buildOrders(ctx.balance(), inputs.valuationPrice(), inputs.privacyPlan());
        return Optional.of(new OrderPlan(PlanState.NONE, orders));
    }

    @Override
    public BigDecimal minRequiredDeposit(BigDecimal price, PrivacyPlan privacyPlan, int divisionCount) {
        if (privacyPlan == null) return null;
        // FIDA 시작 금액의 절반 — 공식이 아닌 운영값(trading-formulas.md 4절)
        return privacyPlan.currentCycleStart().divide(BigDecimal.valueOf(2), Currency.USD.amountScale(), HALF_UP);
    }

    @Override
    public List<PlannedOrder> capBuyOrders(List<PlannedOrder> buyOrders, BigDecimal cap, PlanState state,
                                            StrategyTicker ticker, LocalDate tradeDate) {
        return buyOrders.stream()
                .map(o -> o.price().compareTo(cap) > 0 ? o.withPrice(cap) : o)
                .toList();
    }

    // 예산 축소 — 가장 비싼 매수부터 넘친 금액만큼 줄인다(보유 초과분을 비싼 매수부터 빼는 규칙과 같은 순서)
    @Override
    public List<PlannedOrder> fitBuysToBudget(List<PlannedOrder> buyOrders, BigDecimal budget) {
        BigDecimal excess = AccountBalance.buyTotal(buyOrders).subtract(budget);
        List<PlannedOrder> fitted = new ArrayList<>();
        for (PlannedOrder order : buyOrders) { // 매수는 가격 내림차순으로 온다(PrivacyStrategy leg 순서, 캡은 순서를 바꾸지 않는다)
            int cut = excess.signum() <= 0 ? 0
                    : excess.divide(order.price(), 0, RoundingMode.CEILING).min(BigDecimal.valueOf(order.quantity())).intValue();
            excess = excess.subtract(order.price().multiply(BigDecimal.valueOf(cut)));
            if (cut == 0) fitted.add(order);
            else if (cut < order.quantity()) fitted.add(order.withQuantity(order.quantity() - cut));
        }
        return fitted;
    }
}
