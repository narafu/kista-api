package com.kista.tradingcore.matching.domain.strategy;

import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.tradingcore.matching.domain.model.VrPosition;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static com.kista.shared.kernel.OrderDirection.BUY;
import static com.kista.shared.kernel.OrderDirection.SELL;
import static com.kista.shared.kernel.OrderTiming.AT_CLOSE;
import static com.kista.shared.kernel.OrderTiming.AT_OPEN;
import static com.kista.shared.kernel.OrderType.LOC;
import static com.kista.shared.kernel.OrderType.LIMIT;
import com.kista.shared.kernel.StrategyTicker;

// VR(밸류리밸런싱) 전략 — 매수·매도 사다리 주문 생성
public class VrStrategy {

    // 매수·매도 사다리 최대 단 수
    private static final int MAX_RUNGS = 20;

    // 주문 목록 생성 — V=0: 보유 0이면 bootstrap 매수, 보유가 있으면 주문 없음 / V>0: 매수 사다리(첫 단도 못 사면 bootstrap 매수) + 매도 사다리
    // ticker: 주문에 기록할 거래 종목 (VrPosition은 ticker를 직접 보유하지 않음)
    // referencePrice: bootstrap 매수의 캡 기준가 — 현재가가 없으면 호출측이 전일종가로 대체한다
    // 사다리는 생성 시점 가격 캡을 적용하지 않는다 — 접수 전 VrCycleOrderStrategy.capBuyOrders()가 담당
    public List<PlannedOrder> buildOrders(VrPosition position, StrategyTicker ticker,
                                   BigDecimal referencePrice, LocalDate tradeDate) {
        // V=0이면 밴드가 0이라 사다리 전 단이 $0이 된다 — 첫 포지션만 bootstrap으로 만들고,
        // 체결로 보유가 생긴 뒤에는 다음 롤오버에서 nextValue()가 평가금 기준으로 V를 세울 때까지 주문하지 않는다
        if (position.value().signum() == 0) {
            return position.holdings() == 0 ? buildBootstrapBuyOrders(position, ticker, referencePrice, tradeDate) : List.of();
        }

        // nextValue()는 보유와 무관하게 V를 키우므로 첫 단조차 예산을 넘는 상태가 이어질 수 있다 — 이때 매수만 예산 안 bootstrap으로 대체한다
        // 예산 판정은 buildBuyLadder 한 곳에만 두고 여기서는 결과가 비었는지만 본다
        List<PlannedOrder> buys = buildBuyOrders(position, ticker, tradeDate);
        if (buys.isEmpty()) buys = buildBootstrapBuyOrders(position, ticker, referencePrice, tradeDate);

        List<PlannedOrder> orders = new ArrayList<>(buys);
        orders.addAll(buildSellOrders(position, ticker, tradeDate));
        return orders;
    }

    // governance 상한 — poolLimit(사이클 개장 시점 예수금×비율) 기준이 원칙이지만,
    // 완전 무일푼(개장 예수금=0)으로 시작한 사이클은 poolLimit이 영구히 0으로 고정되므로 이 경우엔 DB상
    // 예수금(pool)을 그대로 상한으로 대신 쓴다. holdings 여부와 무관 — poolLimit은 사이클 개장 시점에
    // 고정되는 값이라 이후 holdings 변화와 독립적이다. bootstrap(remainingBudget)·사다리(buildBuyLadder)
    // 양쪽이 이 값을 공유해야 두 경로의 "이번 사이클에 쓸 수 있는 예산" 판단이 어긋나지 않는다.
    private static BigDecimal governanceLimit(VrPosition position) {
        return position.poolLimit().signum() > 0
                ? position.poolLimit().subtract(position.poolUsed())
                : position.pool();
    }

    // 이번에 매수에 쓸 수 있는 잔여 예산 — 어느 쪽이든 DB상 예수금(pool)은 넘지 않는다.
    static BigDecimal remainingBudget(VrPosition position) {
        return governanceLimit(position).min(position.pool());
    }

    // bootstrap 매수 — 잔여 예산(remainingBudget)을 오늘의 캡 가격으로 LOC 매수
    // 호출측(buildOrders)이 이미 진입 조건을 보장하므로 여기서는 referencePrice 유효성·잔여예산만 확인한다
    // poolUsed는 실제 체결 금액 기준(OrderStore.sumFilledBuyAmountByCycleId)이라 하루 주문이 부분/전액 체결되든
    // 미체결이든 다음날 자동으로 정확한 잔여예산이 재계산된다 — 별도 "며칠째"인지 추적 불필요
    private List<PlannedOrder> buildBootstrapBuyOrders(VrPosition position, StrategyTicker ticker,
                                                 BigDecimal referencePrice, LocalDate tradeDate) {
        if (referencePrice == null || referencePrice.signum() <= 0) return List.of();
        BigDecimal remaining = remainingBudget(position);
        if (remaining.signum() <= 0) return List.of();
        BigDecimal price = PriceCapPolicy.capFor(referencePrice);
        int quantity = remaining.divide(price, 0, java.math.RoundingMode.DOWN).intValue();
        if (quantity <= 0) return List.of();
        return List.of(PlannedOrder.of(tradeDate, ticker, LOC, BUY, quantity, price, AT_CLOSE,
                PlannedOrder.leg("VR_BUY", 1)));
    }

    // 매수 사다리 생성 — 최대 MAX_RUNGS단, 1주씩, poolLimit·pool 한도 내
    // 생성 시점 가격 캡은 적용하지 않는다(cap=null) — 접수 전 VrCycleOrderStrategy.capBuyOrders()가 buildCappedBuyOrders로 재산정
    private List<PlannedOrder> buildBuyOrders(VrPosition position, StrategyTicker ticker, LocalDate tradeDate) {
        return buildBuyLadder(position, ticker, tradeDate, null);
    }

    // 접수 직전 가격 캡 보정 — VrCycleOrderStrategy.capBuyOrders()가 배치 현재가 기준 cap으로 사다리를 다시 만든다
    // position은 plan() 시점과 동일 스냅샷(pool·poolUsed·holdings 등) 재사용, cap만 배치 현재가 기준으로 교체
    // 주의: 사다리(LIMIT+AT_OPEN) 전용 재산정이다 — bootstrap(LOC+AT_CLOSE, PriceCapPolicy.capFor) 주문에는
    // 호출하면 안 된다. bootstrap은 V=0(사다리 전 단이 $0)이거나 첫 단도 예산을 넘는 상태라 사다리로 다시 만들면
    // bootstrap 자체의 캡 가격이 통째로 손실된다. 호출측(BuyOrderPriceCapper)이
    // orderType(LOC vs LIMIT)으로 bootstrap 배치를 가려내 이 함수 호출 자체를 막는다.
    public List<PlannedOrder> buildCappedBuyOrders(VrPosition position, StrategyTicker ticker, LocalDate tradeDate, BigDecimal cap) {
        return buildBuyLadder(position, ticker, tradeDate, cap);
    }

    // 매수 사다리 공통 생성 로직 — cap이 null이면 원가 그대로(계획 생성), 비-null이면 캡 적용(접수 전 보정)
    private List<PlannedOrder> buildBuyLadder(VrPosition position, StrategyTicker ticker, LocalDate tradeDate, BigDecimal cap) {
        // pool 사용 가능 잔여액 — remainingBudget()으로 bootstrap과 동일 기준(governanceLimit·pool 이중 상한)을 공유한다.
        // 두 경로가 각자 상한을 계산하면 한쪽만 고친 뒤 다른 쪽이 방치되는 drift가 재발할 수 있어 단일 계산으로 통일했다.
        BigDecimal poolBudget = remainingBudget(position);

        List<PlannedOrder> rawBuys = new ArrayList<>();
        BigDecimal cumBuyAmount = BigDecimal.ZERO;

        for (int m = 1; m <= MAX_RUNGS; m++) {
            // holdings=0, m=1 → divisor=0: division-by-zero 가드
            int divisor = position.holdings() + m - 1;
            if (divisor < 1) continue;

            // 기본 단가 = lowerBand / divisor
            BigDecimal price = position.buyPrice(m);

            // 가격 캡 적용 — PriceCapPolicy 초과 시 캡 가격으로 교체
            if (cap != null) {
                price = PriceCapPolicy.applyCap(price, cap);
            }

            // poolBudget(governanceLimit·pool 중 더 작은 값) 초과 시 이후 단 전량 제외
            if (cumBuyAmount.add(price).compareTo(poolBudget) > 0) break;

            rawBuys.add(PlannedOrder.of(tradeDate, ticker, LIMIT, BUY, 1, price, AT_OPEN));
            cumBuyAmount = cumBuyAmount.add(price);
        }

        // 캡 후 동일 가격의 연속 rung 수량 병합
        return mergeSamePriceOrders(rawBuys, ticker, tradeDate);
    }

    // 연속 동일 가격 BUY 주문 병합 — 1주×N → N주 1건
    private List<PlannedOrder> mergeSamePriceOrders(List<PlannedOrder> rawBuys, StrategyTicker ticker,
                                             LocalDate tradeDate) {
        if (rawBuys.isEmpty()) return List.of();

        List<PlannedOrder> merged = new ArrayList<>();
        BigDecimal currentPrice = rawBuys.getFirst().price();
        int currentQty = 0;

        for (PlannedOrder o : rawBuys) {
            if (o.price().compareTo(currentPrice) == 0) {
                // 같은 가격이면 수량 누적
                currentQty += o.quantity();
            } else {
                // 가격 전환 시 이전 그룹 확정
                merged.add(PlannedOrder.of(tradeDate, ticker, LIMIT, BUY, currentQty, currentPrice, AT_OPEN,
                        PlannedOrder.leg("VR_BUY", merged.size() + 1)));
                currentPrice = o.price();
                currentQty = o.quantity();
            }
        }
        // 마지막 그룹 추가
        merged.add(PlannedOrder.of(tradeDate, ticker, LIMIT, BUY, currentQty, currentPrice, AT_OPEN,
                PlannedOrder.leg("VR_BUY", merged.size() + 1)));
        return merged;
    }

    // 매도 사다리 생성 — 최대 MAX_RUNGS단, 1주씩. 하루 매도는 최대 MAX_RUNGS주이고 남은 보유분은 다음 날 사다리가 잇는다
    private List<PlannedOrder> buildSellOrders(VrPosition position, StrategyTicker ticker,
                                        LocalDate tradeDate) {
        // holdings=0이면 매도 없음
        if (position.holdings() == 0) return List.of();

        int maxS = Math.min(MAX_RUNGS, position.holdings());
        List<PlannedOrder> sells = new ArrayList<>();

        for (int s = 1; s <= maxS; s++) {
            BigDecimal price = position.sellPrice(s);
            sells.add(PlannedOrder.of(tradeDate, ticker, LIMIT, SELL, 1, price, AT_OPEN,
                    PlannedOrder.leg("VR_SELL", s)));
        }
        return sells;
    }
}
