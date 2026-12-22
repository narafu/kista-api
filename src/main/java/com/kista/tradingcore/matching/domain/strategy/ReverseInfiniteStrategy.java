package com.kista.tradingcore.matching.domain.strategy;

import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.tradingcore.matching.domain.model.InfinitePosition;
import com.kista.tradingcore.matching.domain.model.ReverseModePosition;
import lombok.extern.slf4j.Slf4j;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static com.kista.shared.kernel.OrderDirection.BUY;
import static com.kista.shared.kernel.OrderDirection.SELL;
import static com.kista.shared.kernel.OrderType.LOC;
import static com.kista.shared.kernel.OrderType.MOC;

// 리버스모드(소진 후) 전략 — 별지점 기준 분할 매도 + 쿼터 매수
@Slf4j
public class ReverseInfiniteStrategy {

    // 리버스 LOC 매도 leg (별지점)
    public static final String LOC_SELL_LEG = "REVERSE_INFINITE_LOC_SELL";
    // 리버스 LOC 쿼터매수 leg (별지점 − 0.01, 가격 캡 재산정 대상)
    public static final String LOC_BUY_LEG = "REVERSE_INFINITE_LOC_BUY";

    // 첫날 MOC 매도 leg
    static final String MOC_SELL_LEG = "REVERSE_INFINITE_MOC_SELL";
    // 쿼터매수 예산 소진 MOC 매도 leg
    static final String QUOTA_MOC_SELL_LEG = "REVERSE_INFINITE_QUOTA_MOC_SELL";

    // 소진 직후 첫날: MOC 매도만 생성 (별지점 계산 없이 즉시 청산 시작)
    public List<PlannedOrder> buildFirstDayOrders(ReverseModePosition position, LocalDate tradeDate) {
        int mocSellQuantity = position.calcSellQuantity();
        if (mocSellQuantity < 1) {
            log.warn("[리버스모드 첫날] MOC 매도 수량 0 — holdings={}, divisionCount={}", position.holdings(), position.divisionCount());
            return List.of();
        }
        log.info("[리버스모드 첫날] MOC 매도 {}주", mocSellQuantity);
        return List.of(PlannedOrder.of(tradeDate, position.ticker(), MOC, SELL, mocSellQuantity,
                BigDecimal.ZERO, MOC_SELL_LEG));
    }

    // 두번째 날 이후: LOC 쿼터매수(별지점 아래) + LOC 매도(별지점 위) — 일반모드처럼 매수를 먼저 둔다(접수 순서는 DB 재조회라 무관, 표시 순서용)
    // 쿼터매수 예산 소진 시(별지점은 있으나 1주도 못 사는 경우) 매수 대신 동일 수량 MOC 매도로 청산 가속
    public List<PlannedOrder> buildOrders(ReverseModePosition position, LocalDate tradeDate) {
        if (position.isQuotaBuyExhausted()) {
            return buildQuotaExhaustedOrders(position, tradeDate);
        }

        List<PlannedOrder> orders = new ArrayList<>();

        // LOC 쿼터매수 — 별지점 아래에서 (starPointPrice - $0.01)
        int locBuyQuantity = position.calcLocBuyQuantity();
        if (locBuyQuantity >= 1 && position.starPointPrice() != null) {
            BigDecimal buyPrice = position.starPointPrice().subtract(InfinitePosition.TICK_SIZE);
            orders.add(PlannedOrder.of(tradeDate, position.ticker(), LOC, BUY, locBuyQuantity,
                    buyPrice, LOC_BUY_LEG));
            log.info("[리버스모드] LOC 쿼터매수 {}주 @ {}", locBuyQuantity, buyPrice);
        }

        // LOC 매도 — 별지점 위에서 (starPointPrice 가격으로 LOC)
        int locSellQuantity = position.calcSellQuantity();
        if (locSellQuantity >= 1 && position.starPointPrice() != null) {
            orders.add(PlannedOrder.of(tradeDate, position.ticker(), LOC, SELL, locSellQuantity,
                    position.starPointPrice(), LOC_SELL_LEG));
            log.info("[리버스모드] LOC 매도 {}주 @ 별지점={}", locSellQuantity, position.starPointPrice());
        }

        return orders;
    }

    // 쿼터매수 예산 소진 — 매수 생략, 동일 수량(quarter) MOC 매도로 청산 가속
    private List<PlannedOrder> buildQuotaExhaustedOrders(ReverseModePosition position, LocalDate tradeDate) {
        int mocSellQuantity = position.calcSellQuantity();
        if (mocSellQuantity < 1) {
            log.warn("[리버스모드 예산소진] MOC 매도 수량 0 — holdings={}", position.holdings());
            return List.of();
        }
        log.info("[리버스모드 예산소진] 쿼터매수 불가 → MOC 매도 {}주", mocSellQuantity);
        return List.of(PlannedOrder.of(tradeDate, position.ticker(), MOC, SELL, mocSellQuantity,
                BigDecimal.ZERO, QUOTA_MOC_SELL_LEG));
    }
}
