package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.application.service.kind.PlanRequest;
import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.DcaFrequency;
import com.kista.shared.kernel.DcaShortfallPolicy;
import com.kista.shared.kernel.DcaSizingType;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.domain.model.BrokerCandle;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.model.DcaRule;
import com.kista.tradingcore.matching.domain.model.DcaRuleDecision;
import com.kista.tradingcore.matching.domain.model.DcaSizing;
import com.kista.tradingcore.matching.domain.model.InfinitePosition;
import com.kista.tradingcore.matching.domain.model.PlanState;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.tradingcore.matching.domain.model.StrategyVrDetail;
import com.kista.tradingcore.matching.domain.model.VrPosition;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.DcaCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.DcaInput;
import com.kista.tradingcore.matching.domain.strategy.InfiniteCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.InfiniteStrategy;
import com.kista.tradingcore.matching.domain.strategy.PrivacyCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.PrivacyStrategy;
import com.kista.tradingcore.matching.domain.strategy.ReverseInfiniteStrategy;
import com.kista.tradingcore.matching.domain.strategy.VrCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.VrStrategy;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBase;
import com.kista.tradingcore.trading.application.port.output.CycleCapitalEventPort;
import com.kista.tradingcore.trading.application.port.output.CyclePositionInfiniteDetailPort;
import com.kista.tradingcore.trading.application.port.output.CyclePositionPort;
import com.kista.tradingcore.trading.application.port.output.OrderPort;
import com.kista.tradingcore.trading.application.port.output.StrategyCycleVrPort;
import com.kista.tradingcore.trading.application.port.output.StrategyInfiniteDetailPort;
import com.kista.tradingcore.trading.application.port.output.StrategyVrDetailPort;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.CyclePositionInfiniteDetail;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyCycleVrDetail;
import com.kista.tradingcore.trading.domain.model.StrategyInfiniteDetail;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static com.kista.tradingcore.support.TradingFixtures.aCyclePosition;
import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.when;

// 지침서 03 5절 1번 — 계획 스냅샷: 실제 공식 구현 4종으로 CycleOrderComputer.compute 결과(leg·방향·유형·timing·가격·수량)를 고정한다.
// 전략 축 리팩토링(PlanInput·PlanState·StrategyKind)이 입력 조립을 옮겨도 주문이 한 건도 바뀌지 않는지 보는 기준이다.
// 기대값은 리팩토링 전(a0e66f0) 결과다 — 달라지면 기대값을 고치지 않고 원인을 찾는다(03 9절 중단 조건)
@ExtendWith(MockitoExtension.class)
class CycleOrderPlanSnapshotTest {

    @Mock CyclePositionPort cyclePositionPort;
    @Mock CyclePositionInfiniteDetailPort cyclePositionInfiniteDetailPort;
    @Mock StrategyInfiniteDetailPort strategyInfiniteDetailPort;
    @Mock StrategyCycleVrPort strategyCycleVrPort;
    @Mock StrategyVrDetailPort strategyVrDetailPort;
    @Mock OrderPort orderPort;
    @Mock CycleCapitalEventPort cycleCapitalEventPort;
    @Mock MarketDataClient alpaca;
    @Mock MarketCalendarPort marketCalendarPort;

    CycleOrderComputer computer;

    static final LocalDate TRADE_DATE = LocalDate.of(2026, 7, 10);
    static final UUID VERSION_ID = UUID.randomUUID();
    static final UUID ACCOUNT_ID = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        computer = TestCycleOrderComputers.create(
                new CycleOrderStrategies(List.of(
                        new InfiniteCycleOrderStrategy(new InfiniteStrategy(), new ReverseInfiniteStrategy()),
                        new VrCycleOrderStrategy(new VrStrategy()),
                        new PrivacyCycleOrderStrategy(new PrivacyStrategy()),
                        new DcaCycleOrderStrategy())),
                cyclePositionPort, cyclePositionInfiniteDetailPort, strategyInfiniteDetailPort,
                strategyCycleVrPort, strategyVrDetailPort, orderPort, alpaca, marketCalendarPort, cycleCapitalEventPort);
        lenient().when(cyclePositionInfiniteDetailPort.findLatestByCycleId(any(), anyInt())).thenReturn(List.of());
        lenient().when(strategyInfiniteDetailPort.findByStrategyVersionId(VERSION_ID))
                .thenReturn(Optional.of(new StrategyInfiniteDetail(VERSION_ID, 20)));
        lenient().when(marketCalendarPort.usSessionDateOf(any())).thenAnswer(inv -> ((LocalDate) inv.getArgument(0)).minusDays(1));
    }

    // ───────────── INFINITE ─────────────

    @Test
    @DisplayName("INFINITE 일반모드 — 보유 중(전반)")
    void infinite_normal() {
        var plan = computeInfinite(new AccountBalance(30, bd("50.00"), bd("4000.00")), bd("49.00")).orElseThrow();

        assertThat(lines(plan)).containsExactlyElementsOf(List.of(
                "INFINITE_EARLY_AVG_BUY|BUY|LOC|AT_CLOSE|50.00|3",
                "INFINITE_EARLY_REF_BUY|BUY|LOC|AT_CLOSE|54.54|2",
                "INFINITE_CORRECTION_01|BUY|LOC|AT_CLOSE|45.83|1",
                "INFINITE_CORRECTION_02|BUY|LOC|AT_CLOSE|39.28|1",
                "INFINITE_CORRECTION_03|BUY|LOC|AT_CLOSE|34.37|1",
                "INFINITE_LOC_SELL|SELL|LOC|AT_CLOSE|54.55|7",
                "INFINITE_LIMIT_SELL|SELL|LIMIT|AT_OPEN|60.00|23"));
        assertThat(plan.state()).isInstanceOf(InfinitePosition.class);
        assertThat(plan.displayPosition()).isSameAs(plan.state());
    }

    @Test
    @DisplayName("INFINITE 0회차 — 보유 0, 전일종가로 진입")
    void infinite_round0() {
        var plan = computeInfinite(new AccountBalance(0, null, bd("4000.00")), bd("49.00")).orElseThrow();

        assertThat(lines(plan)).containsExactlyElementsOf(List.of(
                "INFINITE_FIRST_BUY|BUY|LOC|AT_CLOSE|58.79|3",
                "INFINITE_CORRECTION_01|BUY|LOC|AT_CLOSE|50.00|1",
                "INFINITE_CORRECTION_02|BUY|LOC|AT_CLOSE|40.00|1",
                "INFINITE_CORRECTION_03|BUY|LOC|AT_CLOSE|33.33|1"));
        assertThat(plan.state()).isInstanceOf(InfinitePosition.class);
    }

    @Test
    @DisplayName("INFINITE 리버스모드 첫날 — MOC 청산")
    void infinite_reverseFirstDay() {
        StrategyCycle cycle = infiniteCycle();
        when(cyclePositionInfiniteDetailPort.findLatestByCycleId(cycle.id(), 2)).thenReturn(List.of(
                new CyclePositionInfiniteDetail(UUID.randomUUID(), true),
                new CyclePositionInfiniteDetail(UUID.randomUUID(), false)));

        var plan = computer.compute(new AccountBalance(95, bd("52.00"), bd("40.00")), ACCOUNT_ID,
                new PlanRequest(infiniteStrategy(cycle), cycle, TRADE_DATE, bd("49.00"), bd("48.00"), null, null)).orElseThrow();

        assertThat(lines(plan)).containsExactlyElementsOf(List.of(
                "REVERSE_INFINITE_MOC_SELL|SELL|MOC|AT_CLOSE|0|9"));
        assertThat(plan.state()).isInstanceOf(PlanState.ReverseInfinite.class);
        assertThat(plan.displayPosition()).isNull();
    }

    @Test
    @DisplayName("INFINITE 리버스모드 2일차 — 별지점 LOC 매도·쿼터매수")
    void infinite_reverseDay2() {
        StrategyCycle cycle = infiniteCycle();
        when(cyclePositionInfiniteDetailPort.findLatestByCycleId(cycle.id(), 2)).thenReturn(List.of(
                new CyclePositionInfiniteDetail(UUID.randomUUID(), true),
                new CyclePositionInfiniteDetail(UUID.randomUUID(), true)));
        when(alpaca.dailyCandles(any(), any())).thenReturn(candles("50.00", "51.00", "52.00", "53.00", "54.10"));

        var plan = computer.compute(new AccountBalance(80, bd("52.00"), bd("800.00")), ACCOUNT_ID,
                new PlanRequest(infiniteStrategy(cycle), cycle, TRADE_DATE, bd("49.00"), bd("48.00"), null, null)).orElseThrow();

        assertThat(lines(plan)).containsExactlyElementsOf(List.of(
                "REVERSE_INFINITE_LOC_BUY|BUY|LOC|AT_CLOSE|52.01|3",
                "REVERSE_INFINITE_LOC_SELL|SELL|LOC|AT_CLOSE|52.02|8"));
        assertThat(plan.state()).isInstanceOf(PlanState.ReverseInfinite.class);
    }

    // ───────────── VR ─────────────

    @Test
    @DisplayName("VR 일반 — 밴드 사다리")
    void vr_normal() {
        var plan = computeVr(new AccountBalance(100, bd("20.00"), bd("1000.00")), bd("2000.00"), bd("21.00")).orElseThrow();

        assertThat(lines(plan)).containsExactlyElementsOf(List.of(
                "VR_BUY_01|BUY|LIMIT|AT_OPEN|17.00|1",
                "VR_BUY_02|BUY|LIMIT|AT_OPEN|16.83|1",
                "VR_BUY_03|BUY|LIMIT|AT_OPEN|16.67|1",
                "VR_BUY_04|BUY|LIMIT|AT_OPEN|16.50|1",
                "VR_BUY_05|BUY|LIMIT|AT_OPEN|16.35|1",
                "VR_BUY_06|BUY|LIMIT|AT_OPEN|16.19|1",
                "VR_BUY_07|BUY|LIMIT|AT_OPEN|16.04|1",
                "VR_BUY_08|BUY|LIMIT|AT_OPEN|15.89|1",
                "VR_BUY_09|BUY|LIMIT|AT_OPEN|15.74|1",
                "VR_BUY_10|BUY|LIMIT|AT_OPEN|15.60|1",
                "VR_BUY_11|BUY|LIMIT|AT_OPEN|15.45|1",
                "VR_BUY_12|BUY|LIMIT|AT_OPEN|15.32|1",
                "VR_BUY_13|BUY|LIMIT|AT_OPEN|15.18|1",
                "VR_BUY_14|BUY|LIMIT|AT_OPEN|15.04|1",
                "VR_BUY_15|BUY|LIMIT|AT_OPEN|14.91|1",
                "VR_BUY_16|BUY|LIMIT|AT_OPEN|14.78|1",
                "VR_BUY_17|BUY|LIMIT|AT_OPEN|14.66|1",
                "VR_BUY_18|BUY|LIMIT|AT_OPEN|14.53|1",
                "VR_BUY_19|BUY|LIMIT|AT_OPEN|14.41|1",
                "VR_BUY_20|BUY|LIMIT|AT_OPEN|14.29|1",
                "VR_SELL_01|SELL|LIMIT|AT_OPEN|23.00|1",
                "VR_SELL_02|SELL|LIMIT|AT_OPEN|23.23|1",
                "VR_SELL_03|SELL|LIMIT|AT_OPEN|23.47|1",
                "VR_SELL_04|SELL|LIMIT|AT_OPEN|23.71|1",
                "VR_SELL_05|SELL|LIMIT|AT_OPEN|23.96|1",
                "VR_SELL_06|SELL|LIMIT|AT_OPEN|24.21|1",
                "VR_SELL_07|SELL|LIMIT|AT_OPEN|24.47|1",
                "VR_SELL_08|SELL|LIMIT|AT_OPEN|24.73|1",
                "VR_SELL_09|SELL|LIMIT|AT_OPEN|25.00|1",
                "VR_SELL_10|SELL|LIMIT|AT_OPEN|25.27|1",
                "VR_SELL_11|SELL|LIMIT|AT_OPEN|25.56|1",
                "VR_SELL_12|SELL|LIMIT|AT_OPEN|25.84|1",
                "VR_SELL_13|SELL|LIMIT|AT_OPEN|26.14|1",
                "VR_SELL_14|SELL|LIMIT|AT_OPEN|26.44|1",
                "VR_SELL_15|SELL|LIMIT|AT_OPEN|26.74|1",
                "VR_SELL_16|SELL|LIMIT|AT_OPEN|27.06|1",
                "VR_SELL_17|SELL|LIMIT|AT_OPEN|27.38|1",
                "VR_SELL_18|SELL|LIMIT|AT_OPEN|27.71|1",
                "VR_SELL_19|SELL|LIMIT|AT_OPEN|28.05|1",
                "VR_SELL_20|SELL|LIMIT|AT_OPEN|28.40|81"));
        assertThat(plan.state()).isInstanceOf(VrPosition.class);
    }

    @Test
    @DisplayName("VR bootstrap — 보유 0, V=0")
    void vr_bootstrap() {
        var plan = computeVr(new AccountBalance(0, null, bd("3000.00")), BigDecimal.ZERO, bd("21.00")).orElseThrow();

        assertThat(lines(plan)).containsExactlyElementsOf(List.of(
                "VR_BUY_01|BUY|LOC|AT_CLOSE|22.05|28"));
        assertThat(plan.state()).isInstanceOf(VrPosition.class);
    }

    // ───────────── PRIVACY ─────────────

    @Test
    @DisplayName("PRIVACY 기준표 있음")
    void privacy_withBase() {
        StrategyCycle cycle = aStrategyCycle().strategyVersionId(VERSION_ID).startAmount(bd("5000.00")).build();
        Strategy strategy = aStrategy().id(cycle.strategyId()).accountId(ACCOUNT_ID).type(StrategyType.PRIVACY)
                .ticker(StrategyTicker.SOXL).build();
        when(cyclePositionPort.findLatestOne(cycle.id())).thenReturn(Optional.of(aCyclePosition()
                .strategyCycleId(cycle.id()).holdings(BigDecimal.valueOf(40)).avgPrice(bd("25.00"))
                .deposit(bd("3000.00")).closingPrice(bd("40.00")).build()));
        PrivacyTradeBase base = new PrivacyTradeBase(UUID.randomUUID(), bd("25.00"), 40, BigDecimal.ZERO, bd("4000.00"),
                List.of(trade(OrderType.LOC, OrderDirection.BUY, 10, "24.50"),
                        trade(OrderType.LOC, OrderDirection.BUY, 12, "23.80"),
                        trade(OrderType.LOC, OrderDirection.SELL, 8, "27.30"),
                        trade(OrderType.LIMIT, OrderDirection.SELL, 15, "29.90")));

        var plan = computer.compute(new AccountBalance(60, bd("25.00"), bd("3000.00")), ACCOUNT_ID,
                new PlanRequest(strategy, cycle, TRADE_DATE, bd("25.50"), bd("26.10"), base, null)).orElseThrow();

        assertThat(lines(plan)).containsExactlyElementsOf(List.of(
                "PRIVACY_BUY_01|BUY|LOC|AT_CLOSE|23.80|12",
                "PRIVACY_SELL_01|SELL|LOC|AT_CLOSE|27.30|9",
                "PRIVACY_SELL_02|SELL|LIMIT_VWAP|AT_CLOSE|29.90|17"));
        assertThat(plan.state()).isSameAs(PlanState.NONE);
    }

    @Test
    @DisplayName("PRIVACY 기준표 없음 — 전략 차원 skip")
    void privacy_withoutBase() {
        StrategyCycle cycle = aStrategyCycle().strategyVersionId(VERSION_ID).startAmount(bd("5000.00")).build();
        Strategy strategy = aStrategy().id(cycle.strategyId()).accountId(ACCOUNT_ID).type(StrategyType.PRIVACY)
                .ticker(StrategyTicker.SOXL).build();

        assertThat(computer.compute(new AccountBalance(60, bd("25.00"), bd("3000.00")), ACCOUNT_ID,
                new PlanRequest(strategy, cycle, TRADE_DATE, bd("25.50"), bd("26.10"), null, null))).isEmpty();
    }

    // ───────────── DCA ─────────────

    @Test
    @DisplayName("DCA 규칙 due — BUY 계획, SELL은 보유 없음으로 skip")
    void dca_dueAndSkip() {
        StrategyCycle cycle = aStrategyCycle().strategyVersionId(VERSION_ID).startAmount(bd("5000.00")).build();
        Strategy strategy = aStrategy().id(cycle.strategyId()).accountId(ACCOUNT_ID).type(StrategyType.DCA)
                .ticker(StrategyTicker.QLD).build();
        DcaRule buy = new DcaRule("11111111-1111-1111-1111-111111111111", OrderDirection.BUY, DcaFrequency.DAILY, null, null,
                OrderType.MOC, new DcaSizing(DcaSizingType.AMOUNT, bd("500"), null), DcaShortfallPolicy.PARTIAL, List.of());
        DcaRule sell = new DcaRule("22222222-2222-2222-2222-222222222222", OrderDirection.SELL, DcaFrequency.DAILY, null, null,
                OrderType.MOC, new DcaSizing(DcaSizingType.AMOUNT, bd("300"), null), DcaShortfallPolicy.PARTIAL, List.of());
        AccountBalance ledger = new AccountBalance(0, null, bd("2000.00"));
        var dca = new DcaInput(List.of(
                new DcaCycleOrderStrategy.DcaRuleInputs(buy, Currency.USD, List.of(bd("60.00")), ledger, BigDecimal.ZERO,
                        null, bd("61.00"), bd("2000.00")),
                new DcaCycleOrderStrategy.DcaRuleInputs(sell, Currency.USD, List.of(bd("60.00")), ledger, BigDecimal.ZERO,
                        null, bd("61.00"), bd("2000.00"))));

        var plan = computer.compute(ledger, ACCOUNT_ID,
                new PlanRequest(strategy, cycle, TRADE_DATE, bd("60.00"), bd("61.00"), null, dca))
                .orElseThrow();

        assertThat(lines(plan)).containsExactlyElementsOf(List.of(
                "DCA_11111111-1111-1111-1111-111111111111|BUY|MOC|AT_CLOSE|64.05|8"));
        assertThat(plan.skips()).extracting(DcaRuleDecision.Skipped::reason).map(Enum::name).containsExactly("NO_HOLDINGS");
        assertThat(plan.referencePrices()).containsExactly(
                java.util.Map.entry("DCA_11111111-1111-1111-1111-111111111111", bd("61.00")));
        assertThat(plan.state()).isSameAs(PlanState.NONE);
    }

    // ───────────── helpers ─────────────

    private Optional<CycleOrderStrategy.OrderPlan> computeInfinite(AccountBalance balance, BigDecimal prevClose) {
        StrategyCycle cycle = infiniteCycle();
        return computer.compute(balance, ACCOUNT_ID,
                new PlanRequest(infiniteStrategy(cycle), cycle, TRADE_DATE, prevClose, bd("48.00"), null, null));
    }

    private Optional<CycleOrderStrategy.OrderPlan> computeVr(AccountBalance balance, BigDecimal value, BigDecimal currentPrice) {
        StrategyCycle cycle = aStrategyCycle().strategyVersionId(VERSION_ID).startAmount(bd("3000.00"))
                .startDate(TRADE_DATE.minusDays(4)).build();
        Strategy strategy = aStrategy().id(cycle.strategyId()).accountId(ACCOUNT_ID).type(StrategyType.VR)
                .ticker(StrategyTicker.TQQQ).build();
        when(strategyCycleVrPort.findByCycleId(cycle.id()))
                .thenReturn(Optional.of(new StrategyCycleVrDetail(cycle.id(), value, 10, bd("0.75"), 0L)));
        when(strategyVrDetailPort.findByStrategyVersionId(VERSION_ID)).thenReturn(Optional.of(new StrategyVrDetail(
                VERSION_ID, 2, bd("15.00"), 250, 10, 52, 26, 20, bd("1.00"), 26, 26, bd("0.75"))));
        when(orderPort.sumFilledBuyAmountByCycleId(cycle.id())).thenReturn(bd("120.00"));
        when(cyclePositionPort.findFirstOne(cycle.id())).thenReturn(Optional.of(
                CyclePosition.cycleStartSnapshot(cycle.id(), bd("1000.00"), bd("20.00"))));
        return computer.compute(balance, ACCOUNT_ID,
                new PlanRequest(strategy, cycle, TRADE_DATE, bd("20.50"), currentPrice, null, null));
    }

    private static StrategyCycle infiniteCycle() {
        return aStrategyCycle().strategyVersionId(VERSION_ID).startAmount(bd("5000.00")).build();
    }

    private static Strategy infiniteStrategy(StrategyCycle cycle) {
        return aStrategy().id(cycle.strategyId()).accountId(ACCOUNT_ID).type(StrategyType.INFINITE)
                .ticker(StrategyTicker.SOXL).build();
    }

    private static PrivacyTradeBase.PrivacyTrade trade(OrderType type, OrderDirection dir, int qty, String price) {
        return new PrivacyTradeBase.PrivacyTrade(TRADE_DATE, StrategyTicker.SOXL, type, dir, qty, bd(price));
    }

    private static List<BrokerCandle> candles(String... closes) {
        return java.util.Arrays.stream(closes).map(c -> new BrokerCandle(
                TRADE_DATE, BigDecimal.ONE, BigDecimal.ONE, BigDecimal.ONE, new BigDecimal(c), 0L)).toList();
    }

    // 주문 한 줄 — leg|방향|유형|timing|가격|수량
    private static List<String> lines(CycleOrderStrategy.OrderPlan plan) {
        return plan.orders().stream().map(CycleOrderPlanSnapshotTest::line).toList();
    }

    private static String line(PlannedOrder o) {
        return "%s|%s|%s|%s|%s|%d".formatted(o.orderLeg(), o.direction(), o.orderType(), o.timing(),
                o.price() == null ? "null" : o.price().toPlainString(), o.quantity());
    }

    private static BigDecimal bd(String v) {
        return new BigDecimal(v);
    }
}
