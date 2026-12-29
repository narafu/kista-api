package com.kista.tradingcore.matching.domain.strategy;

import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.model.InfinitePosition;
import com.kista.tradingcore.matching.domain.model.PlanState;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("InfiniteCycleOrderStrategy.구성 충돌·리버스 캡 검증")
class InfiniteCycleOrderStrategyTest {

    private static final LocalDate TODAY = LocalDate.of(2025, 1, 15);

    private final InfiniteCycleOrderStrategy strategy = new InfiniteCycleOrderStrategy(null, null);

    // 지정 timing·방향·leg의 계획 주문 생성
    private static PlannedOrder order(OrderTiming timing, OrderDirection direction, String leg) {
        return PlannedOrder.of(TODAY, StrategyTicker.SOXL, OrderType.LOC, direction, 1,
                new BigDecimal("20"), timing, leg);
    }

    private static PlannedOrder closeBuy(String leg) {
        return order(OrderTiming.AT_CLOSE, OrderDirection.BUY, leg);
    }

    private static List<PlannedOrder> corrections() {
        return List.of(closeBuy("INFINITE_CORRECTION_01"), closeBuy("INFINITE_CORRECTION_02"),
                closeBuy("INFINITE_CORRECTION_03"));
    }

    private static List<PlannedOrder> with(List<PlannedOrder> base, PlannedOrder... extra) {
        var all = new ArrayList<>(base);
        all.addAll(List.of(extra));
        return all;
    }

    private static PlannedOrder closeSell(String leg) {
        return order(OrderTiming.AT_CLOSE, OrderDirection.SELL, leg);
    }

    private static final PlannedOrder AVG = closeBuy(InfiniteStrategy.EARLY_AVG_LEG);
    private static final PlannedOrder REF = closeBuy(InfiniteStrategy.EARLY_REF_LEG);
    private static final PlannedOrder MERGED = closeBuy(InfiniteStrategy.EARLY_MERGED_LEG);
    private static final PlannedOrder LOC_SELL = closeSell(InfiniteStrategy.LOC_SELL_LEG);

    @Test
    @DisplayName("같은 구성이면 충돌이 아니다 — 빠진 매수·매도 leg(취소분)는 다시 낼 수 있다")
    void sameShape_noConflict() {
        var plan = with(corrections(), AVG, REF, LOC_SELL);
        assertThat(strategy.conflictsWithExisting(plan, plan)).isFalse();
        assertThat(strategy.conflictsWithExisting(plan, List.of(REF))).isFalse();
        assertThat(strategy.conflictsWithExisting(plan, with(corrections(), AVG, REF))).isFalse();
        assertThat(strategy.conflictsWithExisting(plan, corrections())).isFalse();
        assertThat(strategy.conflictsWithExisting(plan, List.of())).isFalse();
    }

    @Test
    @DisplayName("현재가가 바뀌어 병합 여부가 달라지면 충돌 — 1회분을 두 번 사지 않는다")
    void mergedVersusSplit_conflict() {
        assertThat(strategy.conflictsWithExisting(List.of(AVG, REF), List.of(MERGED))).isTrue();
        assertThat(strategy.conflictsWithExisting(List.of(MERGED), List.of(AVG, REF))).isTrue();
    }

    @Test
    @DisplayName("투자금 추가로 전후반·리버스가 바뀌면 충돌")
    void stageOrModeChanged_conflict() {
        var early = with(corrections(), AVG, REF, LOC_SELL);
        assertThat(strategy.conflictsWithExisting(early, List.of(closeBuy(InfiniteStrategy.LATE_REF_LEG)))).isTrue();
        assertThat(strategy.conflictsWithExisting(early, List.of(closeBuy(ReverseInfiniteStrategy.LOC_BUY_LEG)))).isTrue();
        assertThat(strategy.conflictsWithExisting(early, List.of(closeSell(ReverseInfiniteStrategy.LOC_SELL_LEG)))).isTrue();
    }

    @Test
    @DisplayName("재캡(BUY만 넘김)은 기존 매도와, 마감 후보는 개장 선접수 매도와 비교하지 않는다")
    void otherDirectionOrTiming_ignored() {
        assertThat(strategy.conflictsWithExisting(List.of(AVG, REF), List.of(LOC_SELL))).isFalse();
        var limitSell = order(OrderTiming.AT_OPEN, OrderDirection.SELL, InfiniteStrategy.LIMIT_SELL_LEG);
        assertThat(strategy.conflictsWithExisting(List.of(AVG, REF, LOC_SELL), List.of(limitSell))).isFalse();
    }

    // 예수금 4,000에서 99.99달러 10주로 저장된 리버스 쿼터매수 — 캡 84.00
    @Test
    @DisplayName("리버스 상태의 쿼터매수 재캡은 원장 예수금 ÷ 4 ÷ 캡으로 수량을 다시 정한다")
    void capBuyOrders_reverseBuyInReverseState_recomputesQuantityFromQuota() {
        assertReverseBuyCapped(new PlanState.ReverseInfinite(new BigDecimal("4000.00")), 11);
    }

    // 투자금 20,000 추가로 리버스가 풀린 일반모드 — 새 예수금으로 다시 정하면 71주가 된다
    @Test
    @DisplayName("투자금 추가로 일반모드가 된 뒤 남은 리버스 쿼터매수는 수량을 두고 가격만 캡으로 낮춘다")
    void capBuyOrders_reverseBuyInNormalState_keepsQuantity() {
        assertReverseBuyCapped(new InfinitePosition(new AccountBalance(10, new BigDecimal("100"), new BigDecimal("24000.00")),
                StrategyTicker.SOXL, null, 20), 10);
    }

    private void assertReverseBuyCapped(PlanState state, int expectedQuantity) {
        var buy = closeBuy(ReverseInfiniteStrategy.LOC_BUY_LEG).withPrice(new BigDecimal("99.99")).withQuantity(10);
        var cap = new BigDecimal("84.00");

        assertThat(strategy.needsCapCheck(state)).isTrue();
        assertThat(strategy.capBuyOrders(List.of(buy), cap, state, StrategyTicker.SOXL, TODAY))
                .containsExactly(buy.withPrice(cap).withQuantity(expectedQuantity));
    }

    @Test
    @DisplayName("상태가 없으면 캡 재산정 대상이 아니다")
    void needsCapCheck_noState_false() {
        assertThat(strategy.needsCapCheck(PlanState.NONE)).isFalse();
    }
}
