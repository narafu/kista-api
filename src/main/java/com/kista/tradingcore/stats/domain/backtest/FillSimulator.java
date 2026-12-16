package com.kista.tradingcore.stats.domain.backtest;

import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.tradingcore.stats.domain.model.DailyCandle;
import com.kista.tradingcore.broker.domain.model.Execution;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;

// 체결 판정 SSOT — 백테스트(BacktestEngine)가 사용, MockBrokerAdapter(모의계좌)는 동일 OHLC 규칙을 broker 타입으로 복제
// domain 레이어는 Spring 빈 금지(HexagonalArchitectureTest) — 순수 static 유틸
public final class FillSimulator {

    private FillSimulator() {
        // 인스턴스화 금지 — static 유틸리티
    }

    // 종가 기준 판정 — MOC: 항상 체결 / LOC·LIMIT: 매수는 종가<=지정가, 매도는 종가>=지정가 (경계값 포함)
    // LIMIT의 실제 판정은 fillsOhlc가 저가/고가로 재판정한다
    public static boolean fills(PlannedOrder order, BigDecimal closingPrice) {
        if (order.orderType() == OrderType.MOC || order.orderType() == OrderType.MOO) return true;
        return order.direction() == OrderDirection.BUY
                ? closingPrice.compareTo(order.price()) <= 0
                : closingPrice.compareTo(order.price()) >= 0;
    }

    // 백테스트 전용 OHLC 기반 체결 판정 — LIMIT은 고가/저가 터치로 판정(종가 기준 fills와 다름)
    // LOC는 candle.close() 기준으로 fills()와 동일 조건, LIMIT은 low/high, MOO·MOC는 시가·종가 시장가(매수는 캡 지정가 이하만)
    // externalOrderId는 백테스트엔 실물 주문번호가 없으므로 order.orderLeg()를 그대로 실어 보낸다
    public static List<Execution> simulate(List<PlannedOrder> pendingOrders, DailyCandle candle) {
        List<Execution> executions = new ArrayList<>();
        for (PlannedOrder order : pendingOrders) {
            if (!fillsOhlc(order, candle)) continue;
            BigDecimal fillPrice = isLimitLike(order) ? limitFillPrice(order, candle) : marketFillBasis(order, candle);
            executions.add(Execution.ofManualFill(candle.date(), order.ticker(), order.direction(),
                    order.quantity(), fillPrice, order.orderLeg()));
        }
        return executions;
    }

    // LIMIT 체결가 — 시가가 지정가보다 유리하게 열리면(매수: 시가<지정가, 매도: 시가>지정가) 개장 즉시 시가에 체결된다
    private static BigDecimal limitFillPrice(PlannedOrder order, DailyCandle candle) {
        return order.direction() == OrderDirection.BUY
                ? order.price().min(candle.open())
                : order.price().max(candle.open());
    }

    // 지정가 계열 — LIMIT_VWAP은 일봉 백테스트에서 LIMIT과 동일하게 근사
    private static boolean isLimitLike(PlannedOrder order) {
        return order.orderType() == OrderType.LIMIT || order.orderType() == OrderType.LIMIT_VWAP;
    }

    // 시장가·LOC 체결가 — MOO는 시가, 그 외(MOC/LOC)는 종가
    private static BigDecimal marketFillBasis(PlannedOrder order, DailyCandle candle) {
        return order.orderType() == OrderType.MOO ? candle.open() : candle.close();
    }

    // 시장가(MOO·MOC) 매수 캡 판정 — DCA 매수는 캡 지정가를 달고 온다(증권사는 시가·종가 지정가로 접수).
    // 체결 기준가(MOO 시가, MOC 종가)가 캡 이하일 때만 체결, 지정가 없음(0 이하)·매도는 항상 체결
    private static boolean fillsMarket(PlannedOrder order, DailyCandle candle) {
        if (order.direction() != OrderDirection.BUY || order.price() == null || order.price().signum() <= 0) return true;
        return marketFillBasis(order, candle).compareTo(order.price()) <= 0;
    }

    // 주문타입별 OHLC 체결 조건 — LIMIT은 저가/고가 터치, MOO·MOC는 시장가 캡 판정, LOC는 종가 기준
    // fills()(MOC 항상 체결)와 달리 MOC 매수도 캡을 본다 — 실제 증권사(메리츠·토스)가 MOC 매수를 종가 지정가로 접수하기 때문
    private static boolean fillsOhlc(PlannedOrder order, DailyCandle candle) {
        if (order.orderType() == OrderType.MOO || order.orderType() == OrderType.MOC) return fillsMarket(order, candle);
        if (!isLimitLike(order)) return fills(order, candle.close());
        return order.direction() == OrderDirection.BUY
                ? candle.low().compareTo(order.price()) <= 0
                : candle.high().compareTo(order.price()) >= 0;
    }
}
