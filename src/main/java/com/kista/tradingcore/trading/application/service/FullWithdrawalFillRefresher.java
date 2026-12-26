package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.broker.domain.model.BrokerAccountRef;
import com.kista.tradingcore.calendar.application.service.SessionTradeDates;
import com.kista.tradingcore.trading.adapter.out.persistence.CyclePositionStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.stream.Stream;

// 무한매수 전량 인출 직전 — 마감 리포트 전 취소 주문 중 체결 0·모름으로 기록된 건을 증권사에서 한 번 더 확인한다.
// 취소 직후 조회는 증권사 반영이 늦으면 0으로 남는데, 사이클이 끝나면 마감 리포트가 바로잡지 못한다.
// 체결이 있던 것으로 확인되면 원장 트랜잭션의 거절 판정(UnsettledOrders)이 막는다. 조회 실패는 기존 기록 그대로 판정한다
// 체결 조회 HTTP 포함 — 트랜잭션·계좌 락 밖에서 부른다. package-private — application/service 패키지 전용
@Component
@RequiredArgsConstructor
class FullWithdrawalFillRefresher {

    private final StrategyCycleStore strategyCycleStore;
    private final CyclePositionStore cyclePositionStore;
    private final StrategyLedgerBudget ledgerBudget;        // 리포트 전 취소 주문
    private final CancelledOrderFillRecorder fillRecorder;  // 체결 조회·기록
    private final Clock clock;

    void refresh(Strategy strategy, int shares, BrokerAccountRef account) {
        if (!strategy.isInfinite() || shares <= 0) return;
        StrategyCycle cycle = strategyCycleStore.findLatestByStrategyId(strategy.id()).orElse(null);
        if (cycle == null || cycle.isEnded()) return;
        // 보유 전량을 빼는 인출만 — 일부 인출은 사이클이 이어져 리포트가 바로잡는다
        boolean fullWithdrawal = cyclePositionStore.findLatestOne(cycle.id())
                .filter(p -> p.holdings().compareTo(BigDecimal.valueOf(shares)) == 0)
                .isPresent();
        if (!fullWithdrawal) return;
        List<Order> unconfirmed = SessionTradeDates.tradeDateCandidates(ZonedDateTime.now(clock)).stream()
                .flatMap(date -> Stream.concat(ledgerBudget.unreportedCancelledBuys(cycle, date).stream(),
                        ledgerBudget.unreportedCancelledSells(cycle, date).stream()))
                .filter(o -> o.filledQuantity() == null || o.filledQuantity().signum() == 0) // 확인된 체결분은 덮어쓰지 않는다
                .toList();
        if (!unconfirmed.isEmpty()) {
            fillRecorder.record(unconfirmed, account);
        }
    }
}
