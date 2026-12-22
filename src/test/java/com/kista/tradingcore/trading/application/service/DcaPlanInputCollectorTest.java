package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.matching.domain.strategy.PlanCommon;
import com.kista.shared.kernel.DcaFrequency;
import com.kista.shared.kernel.DcaIndicator;
import com.kista.shared.kernel.DcaOperator;
import com.kista.shared.kernel.DcaShortfallPolicy;
import com.kista.shared.kernel.DcaSizingType;
import com.kista.shared.kernel.DcaSkipReason;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.domain.model.DailyCandleQuery;
import com.kista.tradingcore.broker.domain.model.BrokerCandle;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.matching.domain.model.DcaCondition;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.model.DcaRule;
import com.kista.tradingcore.matching.domain.model.DcaRuleDecision;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategy;
import com.kista.tradingcore.matching.domain.model.DcaSizing;
import com.kista.tradingcore.matching.domain.strategy.DcaCycleOrderStrategy;
import com.kista.tradingcore.support.TradingFixtures;
import com.kista.tradingcore.trading.application.port.output.DcaExecutionPort;
import com.kista.tradingcore.trading.application.port.output.FearGreedIndexPort;
import com.kista.tradingcore.trading.application.port.output.OrderPort;
import com.kista.tradingcore.trading.application.port.output.StrategyDcaDetailPort;
import com.kista.tradingcore.trading.domain.model.BatchContext;
import com.kista.tradingcore.trading.domain.model.DcaExecution;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static com.kista.tradingcore.support.TradingFixtures.anOrder;
import static com.kista.tradingcore.support.TradingFixtures.stockDcaRule;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class DcaPlanInputCollectorTest {

    static final LocalDate TRADE_DATE = LocalDate.of(2026, 10, 14); // KST
    static final LocalDate US_SESSION = LocalDate.of(2026, 10, 13);
    static final LocalDate PREV_OPEN = LocalDate.of(2026, 10, 12); // US_SESSION 직전 개장일 (setUp: 모든 날 개장)

    MarketCalendarPort calendar = mock(MarketCalendarPort.class);
    static final DailyCandleQuery DCA_QUERY = DailyCandleQuery.lastBefore(US_SESSION, 250, DailyCandleQuery.Adjustment.ALL); // 조회 US 세션 이전 확정 250봉(지표용 조정가)
    MarketDataClient marketData = mock(MarketDataClient.class);
    FearGreedIndexPort fearGreedPort = mock(FearGreedIndexPort.class);
    OrderPort orderPort = mock(OrderPort.class);
    StrategyDcaDetailPort dcaDetailPort = mock(StrategyDcaDetailPort.class);
    DcaExecutionPort executionPort = mock(DcaExecutionPort.class);
    com.kista.tradingcore.trading.application.port.output.TradingBatchRunPort batchRunPort =
            mock(com.kista.tradingcore.trading.application.port.output.TradingBatchRunPort.class); // isReported 기본 false
    // BUY 가용(remaining)만 stub하고 취소 SELL 판정은 실제 로직을 태운다
    StrategyLedgerBudget ledgerBudget = spy(new StrategyLedgerBudget(null, orderPort, batchRunPort, null));
    DcaPlanInputCollector collector = new DcaPlanInputCollector(calendar, marketData, fearGreedPort, orderPort,
            dcaDetailPort, executionPort, ledgerBudget);
    DcaCycleOrderStrategy kernel = new DcaCycleOrderStrategy();
    DcaCollected collected; // 직전 plan() 호출의 수집 결과 — 복구 대상 단언용

    static final String KEY = "11111111-1111-1111-1111-111111111111";
    static final String KEY2 = "22222222-2222-2222-2222-222222222222";

    BatchContext ctx;
    AccountBalance ledger = new AccountBalance(0, null, BigDecimal.ZERO); // 원장(최신 cycle_position) — 기본 보유 없음

    @BeforeEach
    void setUp() {
        TradingAccount account = TradingFixtures.tradingAccount(UUID.randomUUID(), UUID.randomUUID());
        Strategy strategy = aStrategy()
                .accountId(account.id())
                .type(StrategyType.DCA)
                .ticker(StrategyTicker.UPRO)
                .build();
        StrategyCycle cycle = aStrategyCycle()
                .strategyId(strategy.id())
                .strategyVersionId(UUID.randomUUID())
                .startAmount(BigDecimal.ZERO)
                .startDate(LocalDate.of(2026, 10, 1))
                .build();
        ctx = new BatchContext(strategy, cycle, account, TradingFixtures.tradingUserProfile(account.userId()));
        doReturn(new BigDecimal("100000")).when(ledgerBudget).remaining(any(), eq(TRADE_DATE)); // 기본: BUY 가용 충분
        when(calendar.usSessionDateOf(TRADE_DATE)).thenReturn(US_SESSION);
        when(calendar.isUsSessionOpen(any())).thenReturn(true);
        when(executionPort.find(any(), any(), eq(TRADE_DATE))).thenReturn(Optional.empty());
        when(marketData.dailyCandles("UPRO", DCA_QUERY)).thenReturn(List.of(
                new BrokerCandle(LocalDate.of(2026, 10, 12), null, null, null, new BigDecimal("87.12"), 0)));
    }

    @Test
    void plans_buy_when_due_and_timing_matches() {
        dca(OrderDirection.BUY, OrderType.MOC);
        List<PlannedOrder> plan = plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger);
        assertThat(plan).singleElement().extracting(PlannedOrder::quantity).isEqualTo(3);
        assertThat(last.skips()).isEmpty();
    }

    @Test
    void stock_account_collects_us_stock_inputs_without_crypto_rules() {
        dca(OrderDirection.BUY, OrderType.MOC);
        collected = collector.collect(ctx, TRADE_DATE, EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger);
        assertThat(collected.inputs().dueRules()).singleElement().satisfies(in -> {
            assertThat(in.currency()).isEqualTo(com.kista.shared.kernel.Currency.USD);
        });
    }

    @Test
    void stock_moo_buy_in_open_batch_plans_moo_whole_shares() {
        dca(OrderDirection.BUY, OrderType.MOO); // 300 / 87.12 → 3주, 캡가 91.48
        List<PlannedOrder> plan = plan(EnumSet.of(OrderTiming.AT_OPEN), List.of(), null, ledger);
        assertThat(plan).singleElement().satisfies(o -> {
            assertThat(o.orderType()).isEqualTo(OrderType.MOO);
            assertThat(o.timing()).isEqualTo(OrderTiming.AT_OPEN);
            assertThat(o.quantity()).isEqualTo(3);
            assertThat(o.price()).isEqualByComparingTo("91.48");
        });
    }

    @Test
    void stock_moc_sell_in_close_batch_plans_moc_whole_shares() {
        dca(OrderDirection.SELL, OrderType.MOC); // 300 / 87.12 → 3주, 전일 종가 기준
        ledger = new AccountBalance(10, new BigDecimal("80.00"), BigDecimal.ZERO);
        List<PlannedOrder> plan = plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger);
        assertThat(plan).singleElement().satisfies(o -> {
            assertThat(o.orderType()).isEqualTo(OrderType.MOC);
            assertThat(o.timing()).isEqualTo(OrderTiming.AT_CLOSE);
            assertThat(o.direction()).isEqualTo(OrderDirection.SELL);
            assertThat(o.quantity()).isEqualTo(3);
            assertThat(o.price()).isEqualByComparingTo("87.12");
        });
    }

    @Test
    void current_price_above_prev_close_becomes_reference_price() {
        dca(OrderDirection.BUY, OrderType.MOC);
        List<PlannedOrder> plan = plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), new BigDecimal("95.00"), ledger);
        assertThat(plan).hasSize(1);
        assertThat(last.referencePrices()).containsEntry("DCA_" + KEY, new BigDecimal("95.00"));
    }

    @Test
    void ignores_other_timing_batch() {
        dca(OrderDirection.BUY, OrderType.MOO);
        assertThat(plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger)).isEmpty();
        verifyNoInteractions(marketData);
        assertThat(last.skips()).isEmpty();
    }

    @Test
    void not_execution_day_records_nothing() {
        config(new DcaRule(KEY, OrderDirection.BUY, DcaFrequency.MONTHLY, null, 1, OrderType.MOC,
                new DcaSizing(DcaSizingType.AMOUNT, new BigDecimal("300"), null), DcaShortfallPolicy.PARTIAL, List.of()));
        assertThat(plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger)).isEmpty();
        verifyNoInteractions(marketData);
        assertThat(last.skips()).isEmpty();
    }

    @Test
    void already_decided_today_skips_without_recording() {
        dca(OrderDirection.BUY, OrderType.MOC);
        when(executionPort.find(ctx.strategy().id(), KEY, TRADE_DATE))
                .thenReturn(Optional.of(DcaExecution.skipped(ctx.strategy().id(), KEY, OrderDirection.BUY, TRADE_DATE, DcaSkipReason.NO_HOLDINGS, null, null)));
        assertThat(plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger)).isEmpty();
        verifyNoInteractions(marketData);
        assertThat(last.skips()).isEmpty();
    }

    @Test
    void existing_dca_order_without_execution_row_recovers_ordered() {
        dca(OrderDirection.BUY, OrderType.MOC);
        Order existing = existingOrder(OrderTiming.AT_CLOSE, OrderType.MOC);
        assertThat(plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(existing), null, ledger)).isEmpty();
        assertThat(collected.recoveries()).containsExactlyEntriesOf(java.util.Map.of(KEY, existing));
        verifyNoInteractions(marketData); // 재판정(시세 재조회) 없이 복구만
    }

    @Test
    void existing_dca_order_with_execution_row_does_nothing() {
        dca(OrderDirection.BUY, OrderType.MOC);
        when(executionPort.find(ctx.strategy().id(), KEY, TRADE_DATE)).thenReturn(Optional.of(
                DcaExecution.ordered(ctx.strategy().id(), KEY, OrderDirection.BUY, TRADE_DATE, UUID.randomUUID(), BigDecimal.valueOf(3), null)));
        Order existing = existingOrder(OrderTiming.AT_CLOSE, OrderType.MOC);
        assertThat(plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(existing), null, ledger)).isEmpty();
        assertThat(collected.recoveries()).isEmpty();
    }

    @Test
    void filled_dca_order_without_execution_row_recovers_ordered_and_plans_nothing() {
        // PLANNED/PLACED 조회에는 안 잡히는 종결 상태(FILLED) 주문 — 이력 누락 재진입에서 2번째 주문을 만들면 안 된다
        dca(OrderDirection.BUY, OrderType.MOC);
        Order filled = anOrder()
                .accountId(ctx.account().id())
                .strategyCycleId(ctx.currentCycle().id())
                .tradeDate(TRADE_DATE)
                .ticker(StrategyTicker.UPRO)
                .orderType(OrderType.MOC)
                .orderLeg("DCA_" + KEY)
                .quantity(BigDecimal.valueOf(3))
                .price(new BigDecimal("91.48"))
                .status(OrderStatus.FILLED)
                .externalOrderId("E1")
                .filledQuantity(BigDecimal.valueOf(3))
                .filledPrice(new BigDecimal("88.00"))
                .build();
        when(orderPort.findByStrategyId(ctx.strategy().id(), TRADE_DATE, TRADE_DATE)).thenReturn(List.of(filled));

        assertThat(plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger)).isEmpty();

        assertThat(collected.recoveries()).containsExactlyEntriesOf(java.util.Map.of(KEY, filled));
        verifyNoInteractions(marketData);
    }

    @Test
    void existing_open_order_is_recovered_even_in_close_batch() {
        // MOO 주문 저장 후 이력 기록 전 중단 — 마감 배치(AT_CLOSE)에서도 ORDERED 복구되어야 이력이 누락되지 않는다
        dca(OrderDirection.BUY, OrderType.MOO);
        Order existing = existingOrder(OrderTiming.AT_OPEN, OrderType.MOO);
        assertThat(plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(existing), null, ledger)).isEmpty();
        assertThat(collected.recoveries()).containsExactlyEntriesOf(java.util.Map.of(KEY, existing));
    }

    @Test
    void candle_failure_records_data_unavailable() {
        dca(OrderDirection.BUY, OrderType.MOC);
        when(marketData.dailyCandles(any(), any())).thenThrow(new RuntimeException("toss down"));
        assertThat(plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger)).isEmpty();
        assertSkipped(DcaSkipReason.DATA_UNAVAILABLE).extracting(DcaRuleDecision.Skipped::referencePrice).isNull();
    }

    @Test
    void sell_subtracts_reserved_quantity() {
        // 원장 5 중 앞 timing 배치가 이미 PLANNED로 5주 매도 계획 — 같은 SELL 규칙이 또 팔면 안 된다
        config(stockDcaRule(KEY, OrderDirection.SELL, "300", OrderType.MOC));
        ledger = new AccountBalance(5, new BigDecimal("80.00"), BigDecimal.ZERO);
        Order reserved = anOrder()
                .accountId(ctx.account().id())
                .strategyCycleId(ctx.currentCycle().id())
                .tradeDate(TRADE_DATE)
                .ticker(StrategyTicker.UPRO)
                .orderType(OrderType.MOO)
                .timing(OrderTiming.AT_OPEN)
                .direction(OrderDirection.SELL)
                .orderLeg("DCA_" + KEY2)
                .quantity(BigDecimal.valueOf(5))
                .price(new BigDecimal("91.48"))
                .build();
        plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(reserved), null, ledger);
        assertSkipped(DcaSkipReason.NO_HOLDINGS);
    }

    // 원장 10, 앞 배치 SELL 4주 접수 후 취소 — 체결 기록(filledQuantity)에 따라 차감량이 달라진다
    private void cancelledSell(BigDecimal filledQuantity) {
        config(sellRule(DcaShortfallPolicy.PARTIAL));
        ledger = new AccountBalance(10, new BigDecimal("80.00"), BigDecimal.ZERO);
        Order cancelled = anOrder()
                .accountId(ctx.account().id())
                .strategyCycleId(ctx.currentCycle().id())
                .tradeDate(TRADE_DATE)
                .ticker(StrategyTicker.UPRO)
                .orderType(OrderType.MOO)
                .timing(OrderTiming.AT_OPEN)
                .direction(OrderDirection.SELL)
                .orderLeg("DCA_" + KEY2)
                .quantity(BigDecimal.valueOf(4))
                .price(new BigDecimal("91.48"))
                .status(OrderStatus.CANCELLED)
                .externalOrderId("E9")
                .filledQuantity(filledQuantity)
                .filledPrice(filledQuantity == null ? null : new BigDecimal("91.48"))
                .build();
        when(orderPort.findCancelledByCycleAndDate(ctx.currentCycle().id(), TRADE_DATE)).thenReturn(List.of(cancelled));
    }

    @Test
    void sell_subtracts_full_quantity_of_cancelled_sell_when_fill_unknown() {
        cancelledSell(null); // 체결 조회 실패 — 4주 전체를 보수적으로 차감
        assertThat(plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger))
                .extracting(PlannedOrder::quantity).containsExactly(6);
    }

    @Test
    void sell_subtracts_only_recorded_fill_of_cancelled_sell() {
        cancelledSell(BigDecimal.ONE); // 4주 중 1주만 체결 기록
        assertThat(plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger))
                .extracting(PlannedOrder::quantity).containsExactly(9);
    }

    @Test
    void sell_does_not_subtract_cancelled_sell_without_fill() {
        cancelledSell(BigDecimal.ZERO); // 가격만 바꾼 재주문 — 원본 수량 이중 차감 없음
        assertThat(plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger))
                .extracting(PlannedOrder::quantity).containsExactly(10);
    }

    @Test
    void sell_does_not_subtract_cancelled_sell_after_report() {
        cancelledSell(null);
        when(batchRunPort.isReported(TRADE_DATE, ctx.strategy().id())).thenReturn(true); // 리포트 후 원장에 이미 반영
        assertThat(plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger))
                .extracting(PlannedOrder::quantity).containsExactly(10);
    }

    @Test
    void sell_ledger_side_wins_when_lower_than_broker() {
        config(sellRule(DcaShortfallPolicy.PARTIAL));
        ledger = new AccountBalance(4, new BigDecimal("80.00"), BigDecimal.ZERO);
        assertThat(plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger))
                .extracting(PlannedOrder::quantity).containsExactly(4);
    }

    @Test
    void sell_over_ledger_rejects_when_policy_reject() {
        // 원장 10 < 희망 15(1305/87.12) — REJECT는 INSUFFICIENT_HOLDINGS(원장이 SELL 상한)
        config(sellRule(DcaShortfallPolicy.REJECT));
        ledger = new AccountBalance(10, new BigDecimal("80.00"), BigDecimal.ZERO);
        assertThat(plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger)).isEmpty();
        assertSkipped(DcaSkipReason.INSUFFICIENT_HOLDINGS);
    }

    @Test
    void sell_over_ledger_caps_to_ledger_when_policy_partial() {
        config(sellRule(DcaShortfallPolicy.PARTIAL));
        ledger = new AccountBalance(10, new BigDecimal("80.00"), BigDecimal.ZERO);
        assertThat(plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger))
                .extracting(PlannedOrder::quantity).containsExactly(10);
    }

    @Test
    void stale_feed_is_data_unavailable() {
        // 직전 개장일은 10-12인데 마지막 봉이 10-09 → 피드 지연
        when(marketData.dailyCandles("UPRO", DCA_QUERY)).thenReturn(List.of(
                new BrokerCandle(LocalDate.of(2026, 10, 9), null, null, null, new BigDecimal("87.12"), 0)));
        dca(OrderDirection.BUY, OrderType.MOC);
        assertThat(plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger)).isEmpty();
        assertSkipped(DcaSkipReason.DATA_UNAVAILABLE).extracting(DcaRuleDecision.Skipped::referencePrice).isNull();
    }

    @Test
    void previous_open_session_skips_holidays() {
        // 10-12 휴장·10-10/11 주말 → 직전 개장일 10-09, 마지막 봉 10-09면 정상
        for (int day = 10; day <= 12; day++) when(calendar.isUsSessionOpen(LocalDate.of(2026, 10, day))).thenReturn(false);
        when(marketData.dailyCandles("UPRO", DCA_QUERY)).thenReturn(List.of(
                new BrokerCandle(LocalDate.of(2026, 10, 9), null, null, null, new BigDecimal("87.12"), 0)));
        dca(OrderDirection.BUY, OrderType.MOC);
        assertThat(plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger)).isNotEmpty();
    }

    @Test
    void candles_are_cached_per_ticker_and_session() {
        dca(OrderDirection.BUY, OrderType.MOC);
        plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger);
        plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger);
        verify(marketData, times(1)).dailyCandles("UPRO", DCA_QUERY);
    }

    @Test
    void previous_open_session_looked_up_once_per_session() {
        dca(OrderDirection.BUY, OrderType.MOC);
        plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger);
        plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger);
        verify(calendar, times(1)).isUsSessionOpen(PREV_OPEN); // 같은 세션 재계획이 직전 개장일 메모를 공유
    }

    @Test
    void candle_failure_is_not_cached() {
        when(marketData.dailyCandles("UPRO", DCA_QUERY))
                .thenThrow(new RuntimeException("toss down"))
                .thenReturn(List.of(new BrokerCandle(LocalDate.of(2026, 10, 12), null, null, null, new BigDecimal("87.12"), 0)));
        dca(OrderDirection.BUY, OrderType.MOC);
        assertThat(plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger)).isEmpty();
        assertThat(plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger)).isNotEmpty();
    }

    @Test
    void avg_price_condition_uses_ledger_avg_price() {
        dcaWith(OrderDirection.BUY, OrderType.MOC, new DcaCondition(DcaIndicator.AVG_PRICE, DcaOperator.LTE, null, new BigDecimal("-5")));
        ledger = new AccountBalance(10, new BigDecimal("80.00"), BigDecimal.ZERO); // 80×0.95=76 < 87.12 → 미충족
        assertThat(plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger)).isEmpty();
        assertSkipped(DcaSkipReason.CONDITION_NOT_MET);
    }

    @Test
    void 같은날_ruleKey_보존_편집후_재발동하지_않는다() {
        // 장중 편집으로 새 버전이 됐어도 ruleKey가 같으면 오늘 판정 이력이 그대로 적용된다 — 신규 규칙(KEY2)만 판정
        config(stockDcaRule(KEY, OrderDirection.BUY, "600", OrderType.MOC), stockDcaRule(KEY2, OrderDirection.BUY, "300", OrderType.MOC));
        when(executionPort.find(ctx.strategy().id(), KEY, TRADE_DATE)).thenReturn(Optional.of(
                DcaExecution.ordered(ctx.strategy().id(), KEY, OrderDirection.BUY, TRADE_DATE, UUID.randomUUID(), BigDecimal.valueOf(3), null)));

        List<PlannedOrder> plan = plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger);

        assertThat(plan).singleElement().extracting(PlannedOrder::orderLeg).isEqualTo("DCA_" + KEY2);
    }

    @Test
    void 같은_시점_규칙은_각자_주문하고_매도는_앞_규칙_계획분을_뺀다() {
        config(stockDcaRule(KEY, OrderDirection.SELL, "300", OrderType.MOC),  // 300/87.12 → 3주
                stockDcaRule(KEY2, OrderDirection.SELL, "300", OrderType.MOC),
                stockDcaRule("33333333-3333-3333-3333-333333333333", OrderDirection.BUY, "300", OrderType.MOC));
        ledger = new AccountBalance(5, new BigDecimal("80.00"), BigDecimal.ZERO);

        List<PlannedOrder> plan = plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger);

        // 원장 5 − 앞 규칙 3 = 2 → 두 번째 SELL은 PARTIAL로 2주
        assertThat(plan).extracting(PlannedOrder::direction, PlannedOrder::quantity)
                .containsExactly(org.assertj.core.groups.Tuple.tuple(OrderDirection.SELL, 3),
                        org.assertj.core.groups.Tuple.tuple(OrderDirection.SELL, 2),
                        org.assertj.core.groups.Tuple.tuple(OrderDirection.BUY, 3));
    }

    @Test
    void 같은_시점_매도_규칙_합계는_원장_보유를_넘지_않는다() {
        // 원장 10 — 두 PARTIAL SELL(각 8주 희망)은 8 + 2
        config(stockDcaRule(KEY, OrderDirection.SELL, "697", OrderType.MOC),   // 697/87.12 → 8주
                stockDcaRule(KEY2, OrderDirection.SELL, "697", OrderType.MOC));
        ledger = new AccountBalance(10, new BigDecimal("80.00"), BigDecimal.ZERO);

        List<PlannedOrder> plan = plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger);

        assertThat(plan).extracting(PlannedOrder::quantity).containsExactly(8, 2);
    }

    @Test
    void 종결_주문_조회는_규칙_수와_무관하게_1회() {
        config(stockDcaRule(KEY, OrderDirection.BUY, "300", OrderType.MOC), stockDcaRule(KEY2, OrderDirection.BUY, "300", OrderType.MOC));

        plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger);

        verify(orderPort, times(1)).findByStrategyId(ctx.strategy().id(), TRADE_DATE, TRADE_DATE);
    }

    @Test
    void 판정할_규칙이_없으면_dueRules는_빈_목록() {
        dca(OrderDirection.BUY, OrderType.MOO);

        DcaCollected result = collector.collect(ctx, TRADE_DATE, EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger);

        assertThat(result.inputs().dueRules()).isEmpty();
        assertThat(result.recoveries()).isEmpty();
    }

    private void fearGreedDca(String threshold) {
        dcaWith(OrderDirection.BUY, OrderType.MOC, new DcaCondition(DcaIndicator.FEAR_GREED, DcaOperator.LTE, null, new BigDecimal(threshold)));
    }

    @Test
    void at_close_fear_greed_uses_snapshot_after_last_close_not_live_value() {
        fearGreedDca("25");
        when(fearGreedPort.afterLastClose()).thenReturn(Optional.of(new BigDecimal("20.00")));

        List<PlannedOrder> plan = plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger);

        assertThat(plan).isNotEmpty();
        verify(fearGreedPort).afterLastClose();
        verify(fearGreedPort, never()).latest();
    }

    @Test
    void at_open_fear_greed_uses_latest_value() {
        dcaWith(OrderDirection.BUY, OrderType.MOO, new DcaCondition(DcaIndicator.FEAR_GREED, DcaOperator.LTE, null, new BigDecimal("25")));
        when(fearGreedPort.latest()).thenReturn(Optional.of(new BigDecimal("20.00")));

        collector.collect(ctx, TRADE_DATE, EnumSet.of(OrderTiming.AT_OPEN), List.of(), null, ledger);

        verify(fearGreedPort).latest();
        verify(fearGreedPort, never()).afterLastClose();
    }

    @Test
    void fear_greed_unavailable_records_data_unavailable() {
        fearGreedDca("25");
        when(fearGreedPort.afterLastClose()).thenReturn(Optional.empty());

        assertThat(plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger)).isEmpty();
        assertSkipped(DcaSkipReason.DATA_UNAVAILABLE).extracting(DcaRuleDecision.Skipped::detail).isEqualTo("공포탐욕지수 조회 실패");
    }

    @Test
    void no_fear_greed_condition_skips_cnn_call() {
        dca(OrderDirection.BUY, OrderType.MOC);

        plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger);

        verifyNoInteractions(fearGreedPort);
    }

    @Test
    void fear_greed_memoized_within_ttl_and_failure_not_cached() {
        fearGreedDca("25");
        when(fearGreedPort.afterLastClose()).thenReturn(Optional.empty(), Optional.of(new BigDecimal("20.00")));

        plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger); // 실패 — 캐시 안 됨
        plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger); // 재조회 성공 — 캐시
        plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger); // 캐시 적중

        verify(fearGreedPort, times(2)).afterLastClose();
    }

    @Test
    void preview_does_not_leave_fear_greed_memo_for_batch() {
        fearGreedDca("25");
        when(fearGreedPort.afterLastClose()).thenReturn(Optional.of(new BigDecimal("20.00")), Optional.of(new BigDecimal("40.00")));

        collector.collectForPreview(ctx, TRADE_DATE, EnumSet.of(OrderTiming.AT_CLOSE), List.of(), ledger);

        // 배치는 미리보기 값(20)이 아니라 자기 시점 값(40)으로 판정한다
        assertThat(plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger)).isEmpty();
        assertSkipped(DcaSkipReason.CONDITION_NOT_MET);
    }

    @Test
    void fear_greed_refetched_after_ttl_expires() {
        fearGreedDca("25");
        when(fearGreedPort.afterLastClose()).thenReturn(Optional.of(new BigDecimal("20.00")));
        Instant start = Instant.parse("2026-10-13T19:30:00Z");
        AtomicReference<Instant> now = new AtomicReference<>(start);
        collector.clock = now::get;

        plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger); // 조회 — 메모
        now.set(start.plus(Duration.ofMinutes(9)));
        plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger); // TTL 안 — 메모 적중
        now.set(start.plus(Duration.ofMinutes(10)));
        plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger); // TTL 경과 — 재조회

        verify(fearGreedPort, times(2)).afterLastClose();
    }

    private static Order plannedBuy(BatchContext c, OrderStatus status, int qty, String price) {
        return anOrder()
                .accountId(c.account().id())
                .strategyCycleId(c.currentCycle().id())
                .tradeDate(TRADE_DATE)
                .ticker(StrategyTicker.UPRO)
                .orderLeg("DCA_" + KEY2)
                .quantity(BigDecimal.valueOf(qty))
                .price(new BigDecimal(price))
                .status(status)
                .build();
    }

    @Test
    void buy_cash_is_ledger_remaining() {
        dca(OrderDirection.BUY, OrderType.MOC);
        doReturn(new BigDecimal("750")).when(ledgerBudget).remaining(any(), eq(TRADE_DATE));
        collected = collector.collect(ctx, TRADE_DATE, EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger);
        assertThat(collected.inputs().dueRules()).singleElement().extracting(DcaCycleOrderStrategy.DcaRuleInputs::availableCash)
                .isEqualTo(new BigDecimal("750"));
    }

    @Test
    void negative_ledger_remaining_clamps_buy_cash_to_zero() {
        dca(OrderDirection.BUY, OrderType.MOC);
        doReturn(new BigDecimal("-30")).when(ledgerBudget).remaining(any(), eq(TRADE_DATE));
        collected = collector.collect(ctx, TRADE_DATE, EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger);
        assertThat(collected.inputs().dueRules()).singleElement().extracting(DcaCycleOrderStrategy.DcaRuleInputs::availableCash)
                .isEqualTo(BigDecimal.ZERO);
    }

    @Test
    void buy_cash_looked_up_once_for_multiple_buy_rules_and_not_for_sell() {
        config(stockDcaRule(KEY, OrderDirection.BUY, "300", OrderType.MOC), stockDcaRule(KEY2, OrderDirection.BUY, "300", OrderType.MOC));
        plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger);
        verify(ledgerBudget, times(1)).remaining(any(), any());
    }

    @Test
    void sell_only_does_not_query_buy_cash() {
        config(sellRule(DcaShortfallPolicy.PARTIAL));
        ledger = new AccountBalance(10, new BigDecimal("80.00"), BigDecimal.ZERO);
        plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger);
        verify(ledgerBudget, never()).remaining(any(), any());
    }

    @Test
    void buy_partial_trims_to_cash_and_reject_skips() {
        // 300/87.12 → 3주, 캡가 약 91.5 — 가용 200이면 2주(PARTIAL) / REJECT는 skip
        doReturn(new BigDecimal("200")).when(ledgerBudget).remaining(any(), eq(TRADE_DATE));
        dca(OrderDirection.BUY, OrderType.MOC);
        assertThat(plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger)).extracting(PlannedOrder::quantity).containsExactly(2);
        config(new DcaRule(KEY, OrderDirection.BUY, DcaFrequency.DAILY, null, null, OrderType.MOC,
                new DcaSizing(DcaSizingType.AMOUNT, new BigDecimal("300"), null), DcaShortfallPolicy.REJECT, List.of()));
        assertThat(plan(EnumSet.of(OrderTiming.AT_CLOSE), List.of(), null, ledger)).isEmpty();
        assertSkipped(DcaSkipReason.INSUFFICIENT_BALANCE);
    }

    CycleOrderStrategy.OrderPlan last; // 직전 plan() 호출의 커널 결과 — skip·기준가 단언용

    // 수집 → 실제 커널 plan() — 기존 DcaRoundPlanner.plan과 같은 입력·결과(주문 목록)를 재현
    private List<PlannedOrder> plan(java.util.Set<OrderTiming> timings, List<Order> existing, BigDecimal currentPrice, AccountBalance ledger) {
        collected = collector.collect(ctx, TRADE_DATE, timings, existing, currentPrice, ledger);
        last = kernel.plan(new PlanCommon(ledger, ctx.strategy().ticker(), TRADE_DATE, null), collected.inputs()).orElseThrow();
        return last.orders();
    }

    private org.assertj.core.api.ObjectAssert<DcaRuleDecision.Skipped> assertSkipped(DcaSkipReason reason) {
        return assertThat(last.skips()).singleElement()
                .satisfies(s -> assertThat(s.ruleKey()).isEqualTo(KEY))
                .satisfies(s -> assertThat(s.reason()).isEqualTo(reason));
    }

    private Order existingOrder(OrderTiming timing, OrderType type) {
        return anOrder()
                .accountId(ctx.account().id())
                .strategyCycleId(ctx.currentCycle().id())
                .tradeDate(TRADE_DATE)
                .ticker(StrategyTicker.UPRO)
                .orderType(type)
                .timing(timing)
                .orderLeg("DCA_" + KEY)
                .quantity(BigDecimal.valueOf(3))
                .price(new BigDecimal("91.48"))
                .build();
    }

    // 15주 희망(1305/87.12) SELL 규칙 — 부족 정책만 바꾼다
    private static DcaRule sellRule(DcaShortfallPolicy policy) {
        return new DcaRule(KEY, OrderDirection.SELL, DcaFrequency.DAILY, null, null, OrderType.MOC,
                new DcaSizing(DcaSizingType.AMOUNT, new BigDecimal("1305"), null), policy, List.of());
    }

    private void config(DcaRule... rules) {
        when(dcaDetailPort.findActiveByStrategyId(ctx.strategy().id())).thenReturn(Optional.of(TradingFixtures.dcaConfig(rules)));
    }

    private void dca(OrderDirection dir, OrderType type) {
        config(stockDcaRule(KEY, dir, "300", type));
    }

    private void dcaWith(OrderDirection dir, OrderType type, DcaCondition... conditions) {
        config(stockDcaRule(KEY, dir, "300", type, conditions));
    }
}
