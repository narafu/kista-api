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

    // 리버스 BUY가 캡을 넘으면 상태가 리버스든(예수금만) 투자금 추가로 풀린 일반모드든 쿼터 예산으로 재산정한다
    @Test
    @DisplayName("리버스 쿼터매수 재캡은 상태의 예수금 ÷ 4 ÷ 캡")
    void capBuyOrders_reverseBuy_usesDepositOfEitherState() {
        var buy = closeBuy(ReverseInfiniteStrategy.LOC_BUY_LEG);
        var cap = new BigDecimal("10.00");
        var deposit = new BigDecimal("1000.00");
        PlanState normal = new InfinitePosition(new AccountBalance(10, new BigDecimal("20"), deposit), StrategyTicker.SOXL, null, 20);

        for (PlanState state : List.of(new PlanState.ReverseInfinite(deposit), normal)) {
            assertThat(strategy.needsCapCheck(state)).isTrue();
            assertThat(strategy.capBuyOrders(List.of(buy), cap, state, StrategyTicker.SOXL, TODAY)).singleElement()
                    .satisfies(o -> {
                        assertThat(o.price()).isEqualByComparingTo("10.00");
                        assertThat(o.quantity()).isEqualTo(25);
                    });
        }
        assertThat(strategy.needsCapCheck(PlanState.NONE)).isFalse();
    }
}
