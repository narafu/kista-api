package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.adapter.out.persistence.OrderStore;
import com.kista.tradingcore.trading.adapter.out.persistence.TradingBatchRunStore;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;

import java.time.LocalDate;
import java.util.List;

// 사이클을 끝내기 전 원장에 반영되지 않은 주문 판정 SSOT(수동 체결 보정 청산·무한매수 전량 인출) — 종료된 사이클의 주문은 마감 리포트가 집계하지 않아 체결이 원장에서 빠진다
// 리포트가 끝난 거래일은 다시 집계하지 않으므로 보지 않는다(접수 결과를 뒤늦게 PLACED로 정정한 날의 종료를 막지 않는다)
final class UnsettledOrders {

    private UnsettledOrders() {}

    static List<Order> find(StrategyCycle cycle, List<LocalDate> tradeDates, TradingBatchRunStore batchRunStore, OrderStore orderStore) {
        return tradeDates.stream()
                .filter(date -> !batchRunStore.isReported(date, cycle.strategyId()))
                .flatMap(date -> orderStore.findByStrategyId(cycle.strategyId(), date, date).stream())
                .filter(o -> cycle.id().equals(o.strategyCycleId()) && o.isStrategyOrder() && mayHaveUnsettledFill(o))
                .toList();
    }

    // 살아 있는 주문이거나, 취소됐지만 부분 체결이 있거나 확인되지 않은(null) 주문
    private static boolean mayHaveUnsettledFill(Order order) {
        return switch (order.status()) {
            case PLANNED, SUBMITTING, PLACED -> true;
            case CANCELLED -> order.externalOrderId() != null
                    && (order.filledQuantity() == null || order.filledQuantity().signum() > 0);
            case FILLED, PARTIALLY_FILLED, FAILED -> false;
        };
    }
}
