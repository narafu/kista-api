package com.kista.tradingcore.matching.domain.strategy;

import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.OrderType;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.tradingcore.matching.domain.model.InfinitePosition;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.stream.Collectors;
import java.util.Set;

import static com.kista.shared.kernel.OrderDirection.BUY;
import static com.kista.shared.kernel.OrderDirection.SELL;
import static com.kista.shared.kernel.OrderTiming.AT_OPEN;
import static com.kista.shared.kernel.OrderType.*;

public class InfiniteStrategy {

    // 장마감 하락 대비 보정 주문 추가 횟수
    private static final int CORRECTION_ORDER_COUNT = 3;

    // 전반 매수①(평단가) / 매수②(기준가) / ①② 동가 병합 leg — canSkipOrderComputation도 같은 상수로 판정
    static final String EARLY_AVG_LEG = "INFINITE_EARLY_AVG_BUY";
    static final String EARLY_REF_LEG = "INFINITE_EARLY_REF_BUY";
    static final String EARLY_MERGED_LEG = "INFINITE_EARLY_MERGED_BUY";
    // 첫 매수(보유 0) 단일 LOC leg — 1회분 전액
    static final String FIRST_BUY_LEG = "INFINITE_FIRST_BUY";
    // 매수① 자리로 식별하는 leg(병합 포함)
    private static final Set<String> AVG_LEGS = Set.of(EARLY_AVG_LEG, EARLY_MERGED_LEG);
    // 전반 1회분을 나눠 갖는 leg — 하나만 있으면 1회분이 다 접수됐다고 볼 수 없다
    private static final Set<String> HALF_LEGS = Set.of(EARLY_AVG_LEG, EARLY_REF_LEG);

    // 전략 계산 — 전반/후반 분기 후 주문 목록 반환
    public List<PlannedOrder> buildOrders(InfinitePosition position, LocalDate tradeDate) {
        if (position.holdings() == 0) return buildFirstBuyOrders(position, tradeDate);
        return position.isEarlyStage()
                ? buildEarlyStageOrders(position, tradeDate)
                : buildLateStageOrders(position, tradeDate);
    }

    // BUY PLANNED 가격이 cap을 초과할 때 cap 기준으로 매수 수량 재산정 + 보정 주문(1주 LOC × 3회) 추가
    // 입력에 이미 correction leg(같은 배치 내 재접수 시점 추가 하락으로 재캡되는 경우)가 섞여 있으면
    // base 주문(평단가/기준가)만 재산정 대상으로 삼는다 — 없으면 그대로 base로 취급
    public List<PlannedOrder> buildCappedBuyOrders(InfinitePosition position, LocalDate tradeDate, List<PlannedOrder> buyOrders, BigDecimal cap) {
        BigDecimal unitAmount = position.unitAmount(); // 단위금액 (실값)
        List<PlannedOrder> baseOrders = buyOrders.stream().filter(order -> !isCorrectionLeg(order)).toList();
        // base 주문 없이 correction leg만 남은 비정상 상태(부분 저장 실패 등) — 재산정 근거가 없어 보정 없이 원본 유지
        if (baseOrders.isEmpty()) return buyOrders;

        // 원래 BUY 주문의 가격 순서: buy①=averagePrice(또는 currentPrice), buy②=locBuyPrice(별지점 − 0.01)
        // 첫 매수(보유 0)·후반이면 단일 LOC, 전반이면 ①②(매수①은 0주라 없을 수 있다)
        // 첫 매수는 base 중 가장 비싼 주문을 기준으로 한다 — 배포 전에 저장된 반반 주문(①②)이 남아 있어도 전액 단일 LOC로 다시 만든다
        List<PlannedOrder> newBuys;
        if (position.holdings() == 0) {
            PlannedOrder highest = baseOrders.stream().max(Comparator.comparing(PlannedOrder::price)).orElseThrow();
            // 계획 때와 같은 원장 상한 — 옛 행(상한 없는 가격)이나 계획 뒤 인출로 1주가 원장을 넘지 않게
            newBuys = computeSingleBuy(tradeDate, position, highest, firstBuyCeiling(position, cap), unitAmount, FIRST_BUY_LEG);
        } else if (!position.isEarlyStage()) {
            PlannedOrder orig = baseOrders.getFirst();
            newBuys = computeSingleBuy(tradeDate, position, orig, cap, unitAmount, orig.orderLeg());
        } else {
            newBuys = computeEarlyBuys(tradeDate, position, baseOrders, cap, unitAmount);
        }

        return withCorrections(tradeDate, position, newBuys);
    }

    // BUY 지정가×수량 합이 budget을 넘는 동안 뒤쪽 correction leg부터 제거 — 보정 가격이 누적수량 의존이라 앞쪽(prefix)만 남긴다
    // base(비-correction) 주문은 건드리지 않는다(수량 축소는 매매 공식 이탈) — 다 빼도 초과면 base만 반환
    public static List<PlannedOrder> trimCorrectionsToBudget(List<PlannedOrder> buys, BigDecimal budget) {
        List<PlannedOrder> trimmed = new ArrayList<>(buys);
        while (AccountBalance.buyTotal(trimmed).compareTo(budget) > 0) {
            int last = trimmed.size() - 1;
            while (last >= 0 && !isCorrectionLeg(trimmed.get(last))) last--;
            if (last < 0) break;
            trimmed.remove(last);
        }
        return trimmed;
    }

    // 재실행 때 base 매수 구성이 달라졌으면(①② ↔ 병합 등) 이미 저장된(PLANNED 포함) 1회분만큼 새 base 매수를 뺀다 — 보정·매도는 그대로 둔다
    // 구성이 같으면 빠진 leg를 그대로 보충한다. 전반 ①②의 한쪽만 살아 있으면 이번 1회분에서 그 금액을 뺀 만큼만 낸다
    static List<PlannedOrder> excludeCoveredBaseBuys(List<PlannedOrder> missing, List<PlannedOrder> candidates, List<PlannedOrder> existing) {
        List<PlannedOrder> existingBase = existing.stream().filter(InfiniteStrategy::isBaseBuy).toList();
        List<PlannedOrder> candidateBase = candidates.stream().filter(InfiniteStrategy::isBaseBuy).toList();
        Set<String> candidateLegs = candidateBase.stream().map(PlannedOrder::orderLeg).collect(Collectors.toSet());
        if (existingBase.stream().allMatch(order -> candidateLegs.contains(order.orderLeg()))) return missing;

        boolean halfOnly = existingBase.size() == 1 && HALF_LEGS.contains(existingBase.getFirst().orderLeg());
        BigDecimal remaining = halfOnly
                ? AccountBalance.buyTotal(candidateBase).subtract(AccountBalance.buyTotal(existingBase))
                : BigDecimal.ZERO;
        // 한쪽만 있는데 구성이 달라졌으면 새 base는 1건(병합·후반)뿐이라 남은 금액을 나눌 필요가 없다
        return missing.stream()
                .filter(order -> !isBaseBuy(order) || remaining.signum() > 0)
                .map(order -> isBaseBuy(order) ? fitToRemaining(order, remaining) : order)
                .toList();
    }

    // 남은 금액만큼 수량 축소 — 잔여가 있으면 최소 1주(earlyBuyQuantity2와 같은 규칙, 소액 1회분의 나머지 절반이 0주가 되지 않게)
    private static PlannedOrder fitToRemaining(PlannedOrder order, BigDecimal remaining) {
        int affordable = Math.max(1, remaining.divide(order.price(), 0, RoundingMode.DOWN).intValue());
        return order.withQuantity(Math.min(order.quantity(), affordable));
    }

    // 1회분 매수(보정 제외) 여부
    private static boolean isBaseBuy(PlannedOrder order) {
        return order.direction() == BUY && !isCorrectionLeg(order);
    }

    // BUY 목록 뒤에 보정 주문 3건을 붙이고, 원장 예수금을 넘으면 뒤쪽부터 생략한다 — 지정가 합계가 예산 밖이면 접수 전체가 거절돼 교착된다
    private List<PlannedOrder> withCorrections(LocalDate tradeDate, InfinitePosition position, List<PlannedOrder> buys) {
        List<PlannedOrder> result = new ArrayList<>(buys);
        for (int i = 0; i < CORRECTION_ORDER_COUNT; i++) {
            addCorrectionOrder(tradeDate, position, result, position.unitAmount(), i + 1);
        }
        return trimCorrectionsToBudget(result, position.deposit());
    }

    // 첫 매수·후반 단일 LOC 매수: unitAmount/min(원래 가격, cap)
    private List<PlannedOrder> computeSingleBuy(LocalDate tradeDate, InfinitePosition position, PlannedOrder orig,
                                                BigDecimal cap, BigDecimal unitAmount, String orderLeg) {
        BigDecimal cappedPrice = orig.price().min(cap);
        int quantity = InfinitePosition.lateBuyQuantity(unitAmount, cappedPrice);
        List<PlannedOrder> buys = new ArrayList<>();
        if (quantity > 0) buys.add(PlannedOrder.of(
                tradeDate, position.ticker(), orig.orderType(), BUY, quantity, cappedPrice, orderLeg));
        return buys;
    }

    // 전반: buy①(averagePrice 기반), buy②(locBuyPrice 기반) — 둘 다 원본에 없을 수 있음
    // DB 조회 순서가 보장되지 않으므로 ①②는 순서가 아니라 leg로 식별한다 — ①②로 식별되지 않는 행은 무시하고 없는 자리는 포지션 기준으로 다시 만든다
    private List<PlannedOrder> computeEarlyBuys(LocalDate tradeDate, InfinitePosition position, List<PlannedOrder> baseOrders, BigDecimal cap, BigDecimal unitAmount) {
        PlannedOrder buy1 = baseOrders.stream().filter(o -> AVG_LEGS.contains(o.orderLeg())).findFirst().orElse(null);
        PlannedOrder buy2 = baseOrders.stream().filter(o -> EARLY_REF_LEG.equals(o.orderLeg())).findFirst().orElse(null);
        // 매수①이 없으면(REF만 남은 경우) 평단가 LOC로 다시 만든다
        BigDecimal avgPrice = buy1 != null ? buy1.price() : position.averagePrice();
        OrderType avgType = buy1 != null ? buy1.orderType() : LOC;
        BigDecimal refPrice = buy2 != null ? buy2.price() : position.locBuyPrice();
        OrderType refType = buy2 != null ? buy2.orderType() : LOC;

        BigDecimal cappedAvg = avgPrice.min(cap);
        BigDecimal cappedRef = refPrice.min(cap);

        // buildEarlyStageOrders와 같은 배분 — 별지점 쪽이 먼저, 평단 쪽이 나머지
        int refQuantity = InfinitePosition.earlyBuyQuantity1(unitAmount, cappedRef);
        int avgQuantity = InfinitePosition.earlyBuyQuantity2(unitAmount, cappedRef, refQuantity, cappedAvg);

        List<PlannedOrder> buys = new ArrayList<>();
        if (cappedAvg.compareTo(cappedRef) == 0) {
            // cappedAvg == cappedRef이면 병합
            buys.add(PlannedOrder.of(tradeDate, position.ticker(), avgType, BUY,
                    avgQuantity + refQuantity, cappedAvg, EARLY_MERGED_LEG));
        } else {
            if (avgQuantity > 0) buys.add(PlannedOrder.of(tradeDate, position.ticker(), avgType, BUY, avgQuantity, cappedAvg, EARLY_AVG_LEG));
            buys.add(PlannedOrder.of(tradeDate, position.ticker(), refType, BUY, refQuantity, cappedRef, EARLY_REF_LEG));
        }
        return buys;
    }

    // correction 주문(INFINITE_CORRECTION_01~03) 여부 — 재진입 캡 계산 시 base 주문과 분리하기 위함
    private static boolean isCorrectionLeg(PlannedOrder order) {
        return isCorrectionLeg(order.orderLeg());
    }

    // 저장된 주문(Order.orderLeg)도 같은 기준으로 판별 — 미리보기 필요 예수금의 보정 주문분 산출용
    public static boolean isCorrectionLeg(String orderLeg) {
        return orderLeg != null && orderLeg.startsWith("INFINITE_CORRECTION_");
    }

    private void addCorrectionOrder(LocalDate tradeDate, InfinitePosition position, List<PlannedOrder> newBuys,
                                    BigDecimal unitAmount, int correctionIndex) {
        int totalQuantity = newBuys.stream().mapToInt(PlannedOrder::quantity).sum();
        if (totalQuantity == 0) {
            return;
        }

        BigDecimal adjustedOrderPrice = unitAmount.divide(BigDecimal.valueOf(totalQuantity + 1), Currency.USD.amountScale(), RoundingMode.FLOOR);
        // 1회분이 너무 작아 내림 결과가 0원이면 생략 — 0원 LOC는 증권사가 매번 거절한다
        if (adjustedOrderPrice.signum() <= 0) return;

        newBuys.add(PlannedOrder.of(tradeDate, position.ticker(), LOC, BUY, 1, adjustedOrderPrice,
                PlannedOrder.leg("INFINITE_CORRECTION", correctionIndex)));
    }

    // 첫 매수(보유 0): 1회분 전액을 별지점(전일종가 × (1+목표수익률)) − 0.01 단일 LOC로 — 체결 확률을 높이는 큰수 가격, 접수 전 cap이 현재가 × 1.05로 낮춘다
    // 매도는 보유가 없어 없다
    // 가격은 원장 예수금을 넘지 않는다 — 최소 1주 보장 수량이 원장을 넘으면 매수 전체가 거절돼 보유 0에서 교착된다(1주 가드는 전일종가 기준)
    private List<PlannedOrder> buildFirstBuyOrders(InfinitePosition position, LocalDate tradeDate) {
        BigDecimal price = firstBuyCeiling(position, position.locBuyPrice());
        List<PlannedOrder> buys = new ArrayList<>();
        buys.add(PlannedOrder.of(tradeDate, position.ticker(), LOC, BUY,
                InfinitePosition.lateBuyQuantity(position.unitAmount(), price), price, FIRST_BUY_LEG));
        return withCorrections(tradeDate, position, buys);
    }

    // 첫 매수 가격 상한 = min(limit, 원장 예수금) — 원장이 0 이하면 상한을 걸지 않는다(가격 0으로 나누지 않고 원장 상한 판정의 예산 거절로 넘긴다)
    private static BigDecimal firstBuyCeiling(InfinitePosition position, BigDecimal limit) {
        return position.deposit().signum() > 0 ? limit.min(position.deposit()) : limit;
    }

    private List<PlannedOrder> buildEarlyStageOrders(InfinitePosition position, LocalDate tradeDate) {
        List<PlannedOrder> buys = new ArrayList<>();
        // 수량은 별지점 − 0.01 쪽이 절반 안에서 먼저 잡고(최소 1주) 남은 금액을 평단가 쪽이 받는다(0주면 미생성)
        int refQuantity = position.calcEarlyBuyQuantityByRefPrice();
        int avgQuantity = position.calcEarlyBuyQuantityByAvgPrice(refQuantity);
        // 주문 목록 순서는 매수①(평단가) → 매수②(별지점)로 유지한다
        if (avgQuantity > 0) buys.add(PlannedOrder.of(tradeDate, position.ticker(), LOC, BUY, avgQuantity,
                position.averagePrice(), EARLY_AVG_LEG));
        buys.add(PlannedOrder.of(tradeDate, position.ticker(), LOC, BUY, refQuantity,
                position.locBuyPrice(), EARLY_REF_LEG));

        // 보정 주문은 BUY만 담긴 시점에 붙인다 — base BUY가 없으면 보정도 없다
        List<PlannedOrder> orders = withCorrections(tradeDate, position, buys);
        addCommonSellOrders(orders, position, tradeDate);
        return orders;
    }

    private List<PlannedOrder> buildLateStageOrders(InfinitePosition position, LocalDate tradeDate) {
        List<PlannedOrder> orders = new ArrayList<>();
        if (position.isFinalRound()) {
            int mocSellQuantity = position.calcMocSellQuantity();
            if (mocSellQuantity >= 1) {
                // 최종회차 — 리버스 플래그가 꺼진 채 소진 구간에 들어온 날(보유 有 등록·리버스 종료 직후·장중 인출)
                // 문헌 4.0은 쿼터손절(1/4) 대신 리버스모드로 넘어가므로 리버스 첫날 규칙(보유 ÷ 분할수/2, 마감 MOC)을 따른다
                orders.add(PlannedOrder.of(tradeDate, position.ticker(), MOC, SELL, mocSellQuantity,
                        BigDecimal.ZERO, "INFINITE_MOC_SELL"));
            }
        } else {
            // LOC 매수 — 별지점 − 0.01
            int buyQuantity = position.calcLateBuyQuantity();
            if (buyQuantity >= 1) {
                orders.add(PlannedOrder.of(tradeDate, position.ticker(), LOC, BUY, buyQuantity,
                        position.locBuyPrice(), "INFINITE_LATE_REF_BUY"));
            }

            orders = withCorrections(tradeDate, position, orders);
            addCommonSellOrders(orders, position, tradeDate);
        }
        return orders;
    }

    private void addCommonSellOrders(List<PlannedOrder> orders, InfinitePosition position, LocalDate tradeDate) {
        // LOC 매도 (별지점, 매수는 별지점 − 0.01) — 마감 배치에서 매수와 같은 position으로 접수 (장중 추가·인출로 T가 바뀌어도 매도·매수 기준가가 맞물린다)
        int locSellQuantity = position.calcLocSellQuantity();
        if (locSellQuantity >= 1) {
            BigDecimal locSellPrice = position.referencePrice();
            orders.add(PlannedOrder.of(tradeDate, position.ticker(), LOC, SELL, locSellQuantity,
                    locSellPrice, "INFINITE_LOC_SELL"));
        }

        // 지정가 매도 (목표가) — 개장 시 선접수
        int limitSellQuantity = position.calcLimitSellQuantity();
        if (limitSellQuantity >= 1) {
            orders.add(PlannedOrder.of(tradeDate, position.ticker(), LIMIT, SELL, limitSellQuantity,
                    position.targetPrice(), AT_OPEN, "INFINITE_LIMIT_SELL"));
        }
    }
}
