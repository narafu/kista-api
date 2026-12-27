package com.kista.tradingcore.stats.domain.backtest;

import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.DcaFrequency;
import com.kista.shared.kernel.DcaIndicator;
import com.kista.shared.kernel.DcaOperator;
import com.kista.shared.kernel.DcaShortfallPolicy;
import com.kista.shared.kernel.DcaSizingType;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.model.DcaCondition;
import com.kista.tradingcore.matching.domain.model.DcaRule;
import com.kista.tradingcore.matching.domain.model.DcaSizing;
import com.kista.tradingcore.matching.domain.model.DcaStrategyConfig;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.DcaCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.InfiniteCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.InfiniteStrategy;
import com.kista.tradingcore.matching.domain.strategy.PlanCommon;
import com.kista.tradingcore.matching.domain.strategy.PlanInput;
import com.kista.tradingcore.matching.domain.strategy.PriceCapPolicy;
import com.kista.tradingcore.matching.domain.strategy.PrivacyCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.PrivacyInput;
import com.kista.tradingcore.matching.domain.strategy.PrivacyStrategy;
import com.kista.tradingcore.matching.domain.strategy.ReverseInfiniteStrategy;
import com.kista.tradingcore.matching.domain.strategy.VrCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.VrStrategy;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBase;
import com.kista.tradingcore.stats.domain.model.DailyCandle;
import com.kista.tradingcore.support.TradingFixtures;
import com.kista.tradingcore.trading.domain.model.SplitConversion;
import com.kista.tradingcore.trading.domain.model.SplitRatio;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Random;

import static com.kista.shared.kernel.OrderDirection.BUY;
import static com.kista.shared.kernel.OrderDirection.SELL;

// 분할·병합을 걸치는 매매 시나리오 — 원장(BacktestKind 잔고)과 증권사 보유수량을 따로 센다
// 두 수량은 같은 체결을 받으므로 환산이 끝난 뒤의 차이는 환산 시점에만 생긴다 — 그 뒤 세션은 차이가 그대로 남을 뿐 새로 검사하는 것이 없다
// 환산한 원장·시세로 주문이 제대로 나오는지는 firstOrders(막은 기간이 끝나고 처음 내는 주문)로 본다
// 하루 순서는 BacktestEngine.runDays와 같다: 체결 → 계획 → 가격 캡 → 예산. 주문은 운영 전략 커널, 환산은 운영 SplitConversion이 한다
final class SplitScenario {

    static final int DAYS = 120;     // 전체 세션 수
    static final int SPLIT_DAY = 60; // 분할 뒤 가격으로 처음 거래하는 세션(인덱스)
    static final int EVE = SPLIT_DAY - 1; // 분할일 주문을 계획하는 직전 세션(인덱스)

    private static final long SEED = 20261227L;  // 고정 시드 — 결과가 마음에 안 든다고 바꾸지 않는다
    private static final int PRICE_SCALE = 4;    // 합성 일봉 가격 자릿수
    private static final int VR_INTERVAL_WEEKS = 2; // VR 주기
    private static final int VR_HOLDINGS = 99; // VR 시작 보유 — 분할 전날 보유가 홀수가 되게(병합 끝수)
    private static final int REVERSE_HOLDINGS = 1000; // INFINITE_REVERSE 시작 보유 — 60세션 매도 뒤에도 주문이 여러 주가 되게
    private static final int INITIAL_HOLDINGS = 100; // 그 밖의 시작 보유 — 역시 분할 전날 보유가 홀수가 된다

    private static final CycleOrderStrategies STRATEGIES = new CycleOrderStrategies(List.of(
            new InfiniteCycleOrderStrategy(new InfiniteStrategy(), new ReverseInfiniteStrategy()),
            new VrCycleOrderStrategy(new VrStrategy()),
            new PrivacyCycleOrderStrategy(new PrivacyStrategy()),
            new DcaCycleOrderStrategy()));

    // 시작 상태 — INFINITE는 별지점(5일 평균)을 읽는 리버스모드를 따로 둔다
    enum Setup { PRIVACY, INFINITE, INFINITE_REVERSE, VR, DCA }

    // 분할 처리 방식
    record Mode(
            int blockDays, // 분할일부터 주문을 막는 세션 수
            int convertAt, // 분할일에서 몇 세션 뒤 계획 직전에 환산하는지(0 = 분할일 첫 주문 전, -1 = 안 함)
            int times      // 환산 횟수(2 = 중복 반영)
    ) {}

    // 세션별 결과 — 그날 체결과 (있으면) 환산까지 끝난 보유수량
    record Result(
            List<BigDecimal> ledger,       // 원장 보유수량
            List<BigDecimal> broker,       // 증권사 보유수량
            List<PlannedOrder> firstOrders // 분할일부터 막은 기간이 끝나고 처음 낸 주문(막지 않으면 분할일 주문)
    ) {}

    private final BacktestKind kind;           // 전략 원장과 종류별 상태
    private final @Nullable SplitRatio ratio;  // null = 분할 없음
    private final Mode mode;                   // 분할 처리 방식
    private final List<DailyCandle> candles;   // 실제 시세(분할일부터 분할 뒤 가격)
    private BigDecimal broker;                 // 증권사 보유수량
    private BigDecimal ledgerClose;            // 원장 최신 행의 종가 — PRIVACY 배수 평가가

    private SplitScenario(Setup setup, @Nullable SplitRatio ratio, Mode mode) {
        this.ratio = ratio;
        this.mode = mode;
        Random random = new Random(SEED);
        List<DailyCandle> unsplit = candles(random);
        this.candles = new ArrayList<>(unsplit.subList(0, SPLIT_DAY));
        unsplit.subList(SPLIT_DAY, DAYS).forEach(c -> candles.add(afterSplit(c)));
        this.kind = kind(setup, unsplit, random);
        this.broker = kind.balance.holdings();
        this.ledgerClose = candles.getFirst().close();
    }

    static Result run(Setup setup, SplitRatio ratio, Mode mode) {
        return new SplitScenario(setup, ratio, mode).run();
    }

    // 분할이 없는 같은 시세에서 같은 기간을 쉰 결과 — 첫 주문 비교 기준
    static Result runWithoutSplit(Setup setup, int blockDays) {
        return new SplitScenario(setup, null, new Mode(blockDays, -1, 0)).run();
    }

    private Result run() {
        List<BigDecimal> ledgers = new ArrayList<>();
        List<BigDecimal> brokers = new ArrayList<>();
        List<PlannedOrder> firstOrders = List.of();
        List<PlannedOrder> pending = List.of(); // 어제 계획한 주문
        for (int i = 0; i < DAYS; i++) {
            DailyCandle candle = candles.get(i);
            int sinceSplit = i - EVE; // 지금 계획할 세션이 분할일에서 몇 세션 뒤인지

            // (1) 체결 — 같은 체결을 원장과 증권사에 각각 반영한다
            List<SimulatedFill> fills = FillSimulator.simulate(acceptedByBroker(pending), candle);
            kind.applyFills(fills);
            for (SimulatedFill fill : fills) {
                broker = fill.direction() == BUY ? broker.add(fill.quantity()) : broker.subtract(fill.quantity());
            }
            // 환산을 기다리는 동안 분할 뒤 세션의 마감 리포트는 미뤄져 원장 종가가 그대로다
            if (sinceSplit <= 0 || sinceSplit > mode.blockDays()) ledgerClose = candle.close();

            // (2) 분할 — 증권사 수량과 시세는 분할일 개장 전에 바뀌고, 원장은 방식이 정한 날 환산한다
            DailyCandle planCandle = candle;
            if (ratio != null && sinceSplit == 0) {
                broker = broker.multiply(ratio.to()).divide(ratio.from(), 0, RoundingMode.DOWN);
                planCandle = afterSplit(candle);
                if (kind instanceof InfiniteBacktestKind infinite) {
                    // 별지점 창은 운영처럼 분할 수정 일봉으로 읽는다
                    List<BigDecimal> closes = List.copyOf(infinite.recentCloses);
                    infinite.recentCloses.clear();
                    closes.forEach(close -> infinite.recentCloses.addLast(afterSplit(close)));
                }
            }
            if (ratio != null && sinceSplit == mode.convertAt()) {
                for (int n = 0; n < mode.times(); n++) convertLedger();
            }

            // (3) 다음 세션 주문 계획 — 차단 중이면 시세 이력만 쌓는다
            LocalDate nextSession = i + 1 < DAYS ? candles.get(i + 1).date() : null;
            if (sinceSplit >= 0 && sinceSplit < mode.blockDays()) {
                // 비교 기준은 운영 엔진이 이력을 쌓게 하고 주문만 버린다 — 아래 이력 처리를 빠뜨리면 분할 쪽만 달라져 드러난다
                if (ratio == null) plan(planCandle, nextSession);
                else keepMarketHistory(candle, planCandle);
                pending = List.of();
            } else {
                pending = plan(planCandle, nextSession);
            }
            if (sinceSplit == mode.blockDays()) firstOrders = pending;
            ledgers.add(kind.balance.holdings());
            brokers.add(broker);
        }
        return new Result(ledgers, brokers, firstOrders);
    }

    // 증권사 보유를 넘는 매도는 거절된다
    private List<PlannedOrder> acceptedByBroker(List<PlannedOrder> orders) {
        BigDecimal sellable = broker;
        List<PlannedOrder> accepted = new ArrayList<>();
        for (PlannedOrder order : orders) {
            if (order.direction() == SELL) {
                BigDecimal quantity = BigDecimal.valueOf(order.quantity());
                if (sellable.compareTo(quantity) < 0) continue;
                sellable = sellable.subtract(quantity);
            }
            accepted.add(order);
        }
        return accepted;
    }

    // 원장 환산 — 계산은 전부 운영 SplitConversion이 하고 결과만 잔고에 넣는다
    private void convertLedger() {
        AccountBalance before = kind.balance;
        SplitConversion converted = SplitConversion.of(TradingFixtures.aCyclePosition()
                .holdings(before.holdings()).avgPrice(before.avgPrice())
                .closingPrice(ledgerClose).deposit(before.deposit()).build(), ratio);
        kind.balance = new AccountBalance(converted.holdings(), converted.avgPrice(), before.deposit());
        ledgerClose = converted.closingPrice();
        // VR 밀린 주기 평가 종가 — 평가일이 분할 전이면 반영한 분할 비율로 나눈다(운영은 VrCycleRolloverService.toLedgerBasis)
        if (kind instanceof VrBacktestKind vr && vr.dueEvaluationCandle != null
                && vr.dueEvaluationCandle.date().isBefore(candles.get(SPLIT_DAY).date())) {
            vr.dueEvaluationCandle = afterSplit(vr.dueEvaluationCandle);
        }
    }

    // 주문을 막은 날에도 쌓이는 시세 이력 — INFINITE 별지점 창과 VR 롤오버 평가 캔들
    private void keepMarketHistory(DailyCandle candle, DailyCandle splitAdjusted) {
        if (kind instanceof InfiniteBacktestKind infinite) {
            infinite.recentCloses.addLast(splitAdjusted.close());
            if (infinite.recentCloses.size() > SeedMarketInputs.CLOSES_BEFORE_START) infinite.recentCloses.removeFirst();
        }
        if (kind instanceof VrBacktestKind vr && !candle.date().isAfter(vr.rolloverBaseDate.plusWeeks(VR_INTERVAL_WEEKS))) {
            vr.dueEvaluationCandle = candle;
        }
    }

    // 하루 주문 — BacktestEngine.planDay + 예산 검증과 같은 순서로 운영 커널을 부른다(엔진 쪽 메서드는 private이라 순서만 옮겼다)
    private List<PlannedOrder> plan(DailyCandle candle, @Nullable LocalDate nextSession) {
        List<String> warnings = new ArrayList<>();
        Optional<PlanInput> prepared = kind.prepareDay(candle, nextSession, warnings);
        if (prepared.isEmpty() || nextSession == null) return List.of();
        // PRIVACY 배수는 운영처럼 원장 최신 행의 종가로 평가한다
        PlanInput input = prepared.get() instanceof PrivacyInput privacy
                ? new PrivacyInput(ledgerClose, privacy.privacyPlan()) : prepared.get();
        CycleOrderStrategy<?> strategy = STRATEGIES.of(kind.type());
        LocalDate planDate = kind.planDate(candle, nextSession);
        Optional<CycleOrderStrategy.OrderPlan> plan = kind.plan(strategy,
                new PlanCommon(kind.balance, kind.ticker, planDate, null), input, nextSession, warnings);
        if (plan.isEmpty()) return List.of();
        List<PlannedOrder> orders = plan.get().orders();

        // 매수 가격 캡
        BigDecimal cap = PriceCapPolicy.capFor(candle.close());
        if (!kind.type().capability().fixesPricesAtPlan()
                && only(orders, BUY).stream().anyMatch(o -> o.price().compareTo(cap) > 0)) {
            orders = PriceCapPolicy.replaceBuysPreservingOrder(orders,
                    strategy.capBuyOrders(only(orders, BUY), cap, plan.get().state(), kind.ticker, planDate));
        }
        // 매수 예산 — 한 번 줄여 보고 그래도 넘으면 매수를 모두 거절한다
        BigDecimal budget = kind.balance.deposit();
        if (AccountBalance.buyTotal(orders).compareTo(budget) > 0) {
            List<PlannedOrder> fitted = strategy.fitBuysToBudget(only(orders, BUY), budget);
            boolean rejected = AccountBalance.buyTotal(fitted).compareTo(budget) > 0;
            orders = PriceCapPolicy.replaceBuysPreservingOrder(orders, rejected ? List.of() : fitted);
        }
        return orders;
    }

    static List<PlannedOrder> only(List<PlannedOrder> orders, OrderDirection direction) {
        return orders.stream().filter(o -> o.direction() == direction).toList();
    }

    // --- 시세 ---

    // 분할 뒤 시장 가격 — 운영 환산 코드의 회귀가 시세까지 바꾸지 않게 직접 나눈다
    private BigDecimal afterSplit(BigDecimal price) {
        return ratio == null ? price : price.multiply(ratio.from()).divide(ratio.to(), PRICE_SCALE, RoundingMode.HALF_UP);
    }

    private DailyCandle afterSplit(DailyCandle c) {
        return new DailyCandle(c.date(), afterSplit(c.open()), afterSplit(c.high()), afterSplit(c.low()), afterSplit(c.close()));
    }

    // 분할이 없었을 때의 일봉 — 평일만, 하루 변동 표준편차 3%
    private static List<DailyCandle> candles(Random random) {
        List<DailyCandle> candles = new ArrayList<>();
        LocalDate date = LocalDate.of(2026, 1, 5);
        double previous = 100;
        while (candles.size() < DAYS) {
            if (date.getDayOfWeek() != DayOfWeek.SATURDAY && date.getDayOfWeek() != DayOfWeek.SUNDAY) {
                double open = previous * (1 + random.nextGaussian() * 0.01);
                double close = previous * (1 + random.nextGaussian() * 0.03);
                double high = Math.max(open, close) * (1 + Math.abs(random.nextGaussian()) * 0.01);
                double low = Math.min(open, close) * (1 - Math.abs(random.nextGaussian()) * 0.01);
                candles.add(new DailyCandle(date, price(open), price(high), price(low), price(close)));
                previous = close;
            }
            date = date.plusDays(1);
        }
        return candles;
    }

    private static BigDecimal price(double value) {
        return BigDecimal.valueOf(value).setScale(PRICE_SCALE, RoundingMode.HALF_UP);
    }

    // --- 전략별 시작 상태 ---

    private BacktestKind kind(Setup setup, List<DailyCandle> unsplit, Random random) {
        DailyCandle first = unsplit.getFirst();
        BigDecimal seed = new BigDecimal("20000");
        return switch (setup) {
            case INFINITE -> new InfiniteBacktestKind(command(StrategyType.INFINITE, StrategyTicker.SOXL, first, seed, INITIAL_HOLDINGS, first.close()),
                    first.close(), List.of());
            // 예수금이 거의 없고 평단이 종가의 두 배 — 첫날 리버스모드에 들어가 분할을 지나도록 나오지 않는다
            case INFINITE_REVERSE -> new InfiniteBacktestKind(command(StrategyType.INFINITE, StrategyTicker.SOXL, first, new BigDecimal("300"),
                    REVERSE_HOLDINGS, first.close().multiply(BigDecimal.TWO)), first.close(), List.of());
            case VR -> {
                VrBacktestKind vr = new VrBacktestKind(command(StrategyType.VR, StrategyTicker.TQQQ, first, seed, VR_HOLDINGS, first.close()), first);
                // 주기 갱신일을 분할 전날(금요일)에 맞춘다 — 막으면 갱신이 밀려 분할 전 종가로 평가한다
                vr.rolloverBaseDate = first.date().minusDays(3);
                yield vr;
            }
            case PRIVACY -> new PrivacyBacktestKind(command(StrategyType.PRIVACY, StrategyTicker.SOXL, first, seed, INITIAL_HOLDINGS, first.close()),
                    first.close(), privacyBases(unsplit, random));
            case DCA -> new DcaBacktestKind(new DcaBacktestCommand(StrategyTicker.QLD, first.date(), unsplit.getLast().date(),
                    new BigDecimal("50000"), INITIAL_HOLDINGS, first.close(), DcaCashFlowMode.SEED_ONLY, new DcaStrategyConfig(dcaRules())),
                    new DcaMarketInputs(unsplit, null, Map.of(), date -> true), candles);
        };
    }

    private static BacktestCommand command(StrategyType type, StrategyTicker ticker, DailyCandle first,
                                           BigDecimal seed, int holdings, BigDecimal avgPrice) {
        return new BacktestCommand(type, ticker, first.date(), first.date().plusYears(1), seed, 20,
                new BigDecimal("15"), VR_INTERVAL_WEEKS, 0, null, holdings, avgPrice, null, null);
    }

    // 매일 500달러 매수, 평단 대비 -30% 이상이면 매일 보유 3% 매도 — 평단을 환산하지 않으면 1→2 분할일에 조건이 깨진다
    private static List<DcaRule> dcaRules() {
        return List.of(
                new DcaRule("rule-1", BUY, DcaFrequency.DAILY, null, null, OrderType.MOC,
                        new DcaSizing(DcaSizingType.AMOUNT, new BigDecimal("500"), null), DcaShortfallPolicy.PARTIAL, List.of()),
                new DcaRule("rule-2", SELL, DcaFrequency.DAILY, null, null, OrderType.MOC,
                        new DcaSizing(DcaSizingType.HOLDING_PERCENT, null, new BigDecimal("3")), DcaShortfallPolicy.PARTIAL,
                        List.of(new DcaCondition(DcaIndicator.AVG_PRICE, DcaOperator.GTE, null, new BigDecimal("-30")))));
    }

    // 기준표 — FIDA 원장을 분할 없는 시세로 굴린 뒤 분할일부터 수량과 가격을 분할 뒤 기준으로 바꾼다
    // 수량은 모두 짝수라 2→1에서도 기준표에는 끝수가 없다
    // MOC 매도가 매일 있는 이유: 환산하지 않은 병합 원장은 목표보다 보유가 많아 매수를 모두 빼므로, 매도까지 없으면 늦은 환산이 우연히 맞는다
    private Map<LocalDate, PrivacyTradeBase> privacyBases(List<DailyCandle> unsplit, Random random) {
        Map<LocalDate, PrivacyTradeBase> bases = new HashMap<>();
        BigDecimal cycleStart = new BigDecimal("40000");
        AccountBalance fida = new AccountBalance(200, unsplit.getFirst().close(), new BigDecimal("20000"));
        for (int i = 1; i < DAYS; i++) {
            DailyCandle session = unsplit.get(i);
            BigDecimal previousClose = unsplit.get(i - 1).close();
            List<PlannedOrder> orders = List.of(
                    fidaOrder(session, BUY, OrderType.LOC, previousClose, "1.01", randomQuantity(random)),
                    fidaOrder(session, BUY, OrderType.LOC, previousClose, "0.96", randomQuantity(random)),
                    fidaOrder(session, SELL, OrderType.LOC, previousClose, "1.01", randomQuantity(random)),
                    fidaOrder(session, SELL, OrderType.MOC, previousClose, "1", 4));
            boolean split = i >= SPLIT_DAY && ratio != null;
            BigDecimal realizedPnl = fida.bookValue().subtract(cycleStart);
            bases.put(session.date(), new PrivacyTradeBase(null, split ? afterSplit(fida.avgPrice()) : fida.avgPrice(),
                    split ? afterSplit(fida.wholeShares()) : fida.wholeShares(), realizedPnl, cycleStart,
                    orders.stream().map(o -> new PrivacyTradeBase.PrivacyTrade(o.tradeDate(), o.ticker(), o.orderType(), o.direction(),
                            split ? afterSplit(o.quantity()) : o.quantity(),
                            split ? Currency.USD.round(afterSplit(o.price())) : o.price())).toList()));
            fida = fida.applyExecutions(FillSimulator.simulate(orders, session));
        }
        return bases;
    }

    private static PlannedOrder fidaOrder(DailyCandle session, OrderDirection direction, OrderType type,
                                          BigDecimal previousClose, String multiplier, int quantity) {
        return PlannedOrder.of(session.date(), StrategyTicker.SOXL, type, direction, quantity,
                Currency.USD.round(previousClose.multiply(new BigDecimal(multiplier))), OrderTiming.AT_CLOSE);
    }

    // 6~12주 사이 짝수
    private static int randomQuantity(Random random) {
        return 2 * (3 + random.nextInt(4));
    }

    private int afterSplit(int quantity) {
        return BigDecimal.valueOf(quantity).multiply(ratio.to()).divide(ratio.from()).intValueExact();
    }
}
