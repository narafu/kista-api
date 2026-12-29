package com.kista.tradingcore.matching.domain.strategy;

import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.matching.domain.model.PrivacyPlan;
import com.kista.tradingcore.matching.domain.model.InfinitePosition;
import com.kista.tradingcore.matching.domain.model.ReverseModePosition;
import com.kista.tradingcore.matching.domain.model.PlanState;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

import static java.math.RoundingMode.HALF_UP;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.kernel.StrategyDefaults;
import com.kista.shared.kernel.StrategyTicker;


// INFINITE 전략의 주문 계획 + 최소금액 정책
// 기존 TradingOrderPlanner.calcInfinite + CycleRotationService.resolveMinRequired(INFINITE) 이전
@Slf4j
@RequiredArgsConstructor
public class InfiniteCycleOrderStrategy implements CycleOrderStrategy<InfiniteInput> {

    // 사이클 재등록 최소금액 계수 — 현재가 × (divisionCount × 2)
    // 1회분(unitAmount = 시드 ÷ 분할수)이 전일종가의 2배 — 첫 매수 단일 LOC(최대 전일종가 × 1.2)도 1주 이상 들어간다
    private static final double MIN_DEPOSIT_FACTOR = 2.0;

    private final InfiniteStrategy infiniteStrategy;
    private final ReverseInfiniteStrategy reverseStrategy; // 리버스모드 전략

    @Override
    public StrategyType cycleType() { return StrategyType.INFINITE; }

    @Override
    public Class<InfiniteInput> inputType() { return InfiniteInput.class; }

    // 마감 base 주문은 하루에 한 구성(전반 ①②·병합·후반·첫 매수·리버스)만 낸다 — 재계산 사이 현재가(캡 병합)나 원장(투자금 추가·인출)이 바뀌어
    // 구성이 달라지면 leg 이름이 달라 슬롯 비교로는 못 거르고 1회분을 두 번 사게 된다
    // 후보에 없는 방향의 기존 주문은 비교하지 않는다(재캡은 BUY만 넘긴다), 같은 구성에서 빠진 leg(취소분)는 다시 낼 수 있다
    @Override
    public boolean conflictsWithExisting(List<PlannedOrder> candidates, List<PlannedOrder> existingOrders) {
        Set<String> candidateLegs = candidates.stream().filter(InfiniteCycleOrderStrategy::isCloseBase)
                .map(PlannedOrder::orderLeg).collect(Collectors.toSet());
        Set<OrderDirection> candidateDirections = candidates.stream().filter(InfiniteCycleOrderStrategy::isCloseBase)
                .map(PlannedOrder::direction).collect(Collectors.toSet());
        return existingOrders.stream().filter(InfiniteCycleOrderStrategy::isCloseBase)
                .anyMatch(o -> candidateDirections.contains(o.direction()) && !candidateLegs.contains(o.orderLeg()));
    }

    private static boolean isCloseBase(PlannedOrder order) {
        return order.timing() == OrderTiming.AT_CLOSE && !InfiniteStrategy.isCorrectionLeg(order.orderLeg());
    }

    @Override
    public Optional<OrderPlan> plan(PlanCommon ctx, InfiniteInput inputs) {
        // 리버스모드 분기 — cycle_position 최신 행의 isReverseMode가 true이면 리버스모드 전략 사용
        if (inputs.isReverseMode()) {
            return planReverseMode(ctx, inputs);
        }
        return planNormalMode(ctx, inputs);
    }

    // 일반 모드 — InfiniteStrategy 사용
    private Optional<OrderPlan> planNormalMode(PlanCommon ctx, InfiniteInput inputs) {
        // 0회차(holdings==0)에서 전일종가 없으면 InfinitePosition 생성 자체가 불가
        if (ctx.balance().wholeShares() == 0 && inputs.prevClosePrice() == null) {
            throw new IllegalStateException("%s의 전일 종가를 조회하지 못했습니다.".formatted(ctx.ticker().name()));
        }
        int divisionCount = inputs.divisionCount() != null ? inputs.divisionCount() : StrategyDefaults.DEFAULT_DIVISION_COUNT;
        InfinitePosition position = new InfinitePosition(ctx.balance(), ctx.ticker(), inputs.prevClosePrice(), divisionCount);
        List<PlannedOrder> orders = infiniteStrategy.buildOrders(position, ctx.tradeDate());
        log.info("[accountId={}] 전략 계산(일반모드): priceOffsetRate={}, currentRound={}, unitAmount={}, orders={}",
                ctx.accountId(), position.priceOffsetRate(), position.currentRound(),
                position.unitAmount(), orders.size());
        return Optional.of(new OrderPlan(position, orders));
    }

    // 리버스모드 — 별지점 기준 매도/쿼터매수
    // isFirstReverseDay=true이면 첫날 MOC 즉시 청산, false이면 LOC 분할 매도 + 쿼터매수
    private Optional<OrderPlan> planReverseMode(PlanCommon ctx, InfiniteInput inputs) {
        ReverseModePosition position = ReverseModePosition.of(
                ctx.balance(),
                ctx.ticker(),
                inputs.divisionCount() != null ? inputs.divisionCount() : StrategyDefaults.DEFAULT_DIVISION_COUNT,
                inputs.starPointPrice()
        );

        List<PlannedOrder> orders = inputs.isFirstReverseDay()
                ? reverseStrategy.buildFirstDayOrders(position, ctx.tradeDate())
                : reverseStrategy.buildOrders(position, ctx.tradeDate());

        log.info("[accountId={}] 전략 계산(리버스모드): isFirstDay={}, holdings={}, starPointPrice={}, orders={}",
                ctx.accountId(), inputs.isFirstReverseDay(), position.holdings(), position.starPointPrice(), orders.size());
        // 캡 재산정(쿼터 예산 = 원장 예수금/4)에 필요한 예수금만 넘긴다 — 일반모드 포지션이 아니므로 미리보기 화면에도 나가지 않는다
        return Optional.of(new OrderPlan(new PlanState.ReverseInfinite(ctx.balance().deposit()), orders));
    }

    @Override
    public BigDecimal minRequiredDeposit(BigDecimal price, PrivacyPlan privacyPlan, int divisionCount) {
        if (price == null) return null;
        BigDecimal multiplier = BigDecimal.valueOf(divisionCount * MIN_DEPOSIT_FACTOR);
        return price.multiply(multiplier).setScale(Currency.USD.amountScale(), HALF_UP);
    }

    @Override
    public List<PlannedOrder> capBuyOrders(List<PlannedOrder> buyOrders, BigDecimal cap, PlanState state,
                                            StrategyTicker ticker, LocalDate tradeDate) {
        return switch (state) {
            // 리버스 쿼터매수 — 가격만 캡, 수량은 쿼터 예산 ÷ 캡 가격으로 재산정(일반모드 캡과 같은 예산 보존 방식)
            case PlanState.ReverseInfinite reverse -> buyOrders.stream()
                    .map(o -> isReverseQuotaBuy(o) ? capReverseQuotaBuy(o, cap, reverse.deposit()) : o).toList();
            // 접수 전 투자금 추가·0주 인출로 리버스가 풀리면 일반모드 상태로 리버스 BUY가 들어온다 — 새 예수금은 이 주문의 예산이 아니므로 가격만 낮춘다
            case InfinitePosition position when buyOrders.stream().anyMatch(InfiniteCycleOrderStrategy::isReverseQuotaBuy) ->
                    PriceCapPolicy.capPrices(buyOrders, cap);
            case InfinitePosition position -> infiniteStrategy.buildCappedBuyOrders(position, tradeDate, buyOrders, cap);
            case null, default -> buyOrders;
        };
    }

    private static boolean isReverseQuotaBuy(PlannedOrder order) {
        return ReverseInfiniteStrategy.LOC_BUY_LEG.equals(order.orderLeg());
    }

    private static PlannedOrder capReverseQuotaBuy(PlannedOrder order, BigDecimal cap, BigDecimal deposit) {
        if (order.price().compareTo(cap) <= 0) return order;
        // 같은 원장이면 캡 가격이 원래 매수가보다 낮아 수량은 원래 이상이 된다 — 쿼터 예산 상한은 그대로
        return order.withPrice(cap).withQuantity(ReverseModePosition.quotaBuyQuantity(deposit, cap));
    }

    @Override
    public List<PlannedOrder> fitBuysToBudget(List<PlannedOrder> buyOrders, BigDecimal budget) {
        return InfiniteStrategy.trimCorrectionsToBudget(buyOrders, budget);
    }

    @Override
    public boolean needsCapCheck(PlanState state) {
        return state instanceof InfinitePosition || state instanceof PlanState.ReverseInfinite;
    }
}
