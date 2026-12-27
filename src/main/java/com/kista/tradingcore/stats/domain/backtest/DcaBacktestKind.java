package com.kista.tradingcore.stats.domain.backtest;

import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.DcaIndicator;
import com.kista.shared.kernel.DcaSkipReason;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.matching.domain.model.DcaIndicators;
import com.kista.tradingcore.matching.domain.model.DcaRule;
import com.kista.tradingcore.matching.domain.model.DcaRuleDecision;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.DcaCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.DcaInput;
import com.kista.tradingcore.matching.domain.strategy.DcaSchedule;
import com.kista.tradingcore.matching.domain.strategy.PlanCommon;
import com.kista.tradingcore.matching.domain.strategy.PlanInput;
import com.kista.tradingcore.stats.domain.model.DailyCandle;
import com.kista.tradingcore.stats.domain.model.ReturnMetrics;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Collectors;

import static com.kista.shared.kernel.OrderDirection.BUY;
import static java.math.RoundingMode.HALF_UP;

// DCA 시뮬레이션 — 영구 사이클(롤오버·재시작 없음), 입금·회차·체결 집계만 얹는다
// 다음 세션이 실행일인 규칙만 판정한다(운영 배치와 같은 순서: 실행일 → 입력 수집 → plan)
// 캔들 D 종가까지의 지표·D 장 마감 뒤 공포탐욕지수로 세션 N(nextSession) 주문을 만든다 — 운영 N 배치가 보는 값과 같다
final class DcaBacktestKind extends BacktestKind {

    private static final BigDecimal UNLIMITED_CASH = BigDecimal.valueOf(Long.MAX_VALUE); // 필요 금액 판정용 — 예수금 제한 없음

    private final DcaBacktestCommand command; // 규칙 목록·현금 흐름 방식
    private final DcaMarketInputs inputs;     // 지표 일봉·공포탐욕지수·거래일 판정·직전 세션 캔들
    private final IndicatorWindow window;     // 지표용 종가 창
    private final Map<LocalDate, BigDecimal> opens; // 세션별 시가(분할 수정) — 개장 배치가 보는 현재가 대용

    BigDecimal totalDeposited = BigDecimal.ZERO; // 회차마다 입금한 누계(부족분 충전 포함)
    BigDecimal buyAmount = BigDecimal.ZERO;      // 매수 체결 금액 누계
    int buyQuantity;                             // 매수 체결 수량 누계
    private int topUpRounds;                                // 부족분을 충전한 회차 수
    private BigDecimal topUpAmount = BigDecimal.ZERO;       // 부족분 충전 누계(totalDeposited에 포함)
    int orderedCount;                            // 낸 주문 수(규칙 × 실행일)
    int filledCount;                             // 체결된 주문 수
    final Map<DcaSkipReason, Integer> skipCounts = new EnumMap<>(DcaSkipReason.class); // 건너뜀 사유별 건수
    final Map<String, RuleTally> ruleTallies = new HashMap<>(); // ruleKey → 규칙별 주문·체결·건너뜀 건수
    // 데이터 결측(지표 워밍업 부족·상장 전·공포탐욕지수 결측)으로 건너뛴 판정 — 규칙 × 실행일 건수를 경고 1건으로
    private final GapSummary dataGaps = new GapSummary((from, to, rounds) ->
            from + " ~ " + to + " 사이 " + rounds + "건은 종가·지표·공포탐욕지수 데이터가 없어 주문하지 않았습니다.");

    DcaBacktestKind(DcaBacktestCommand command, DcaMarketInputs inputs, List<DailyCandle> candles) {
        super(command.ticker(), command.seed(), command.initialHoldings(), command.initialAvgPrice(), candles.getFirst().close());
        this.command = command;
        this.inputs = inputs;
        this.window = new IndicatorWindow(inputs.indicatorCandles());
        this.opens = candles.stream().collect(Collectors.toMap(DailyCandle::date, DailyCandle::open));
    }

    @Override
    StrategyType type() {
        return StrategyType.DCA;
    }

    // 다음 세션 실행일 규칙의 입력 — 실행일 규칙이 없거나 마지막 캔들이면 empty
    @Override
    Optional<PlanInput> prepareDay(DailyCandle candle, LocalDate nextSession, List<String> warnings) {
        if (nextSession == null) return Optional.empty(); // 마지막 캔들 — 체결될 세션이 없다
        List<DcaRule> due = command.config().rules().stream()
                .filter(rule -> DcaSchedule.isExecutionDay(nextSession, rule, inputs.isOpen()))
                .toList();
        if (due.isEmpty()) return Optional.empty();

        // 회차마다 입금 — 실행일인 매수 규칙 금액 합계를 계획 전에 원장에 넣는다(조건 미충족이어도 입금은 일정대로)
        if (command.cashFlowModeOrDefault() == DcaCashFlowMode.DEPOSIT_PER_ROUND) {
            deposit(due.stream()
                    .filter(rule -> rule.direction() == BUY)
                    .map(rule -> rule.sizing().amount())
                    .reduce(BigDecimal.ZERO, BigDecimal::add));
        }

        List<BigDecimal> closes = window.closesFor(candle); // 결측이면 null — 커널이 DATA_UNAVAILABLE로 건너뛴다
        BigDecimal fearGreed = inputs.fearGreed().get(candle.date());
        List<DcaCycleOrderStrategy.DcaRuleInputs> dueInputs = due.stream()
                .map(rule -> {
                    boolean sell = rule.direction() == OrderDirection.SELL;
                    // 백테스트엔 기존 예약 주문·체결 전 약정이 없다 — 상한은 원장 그대로
                    // 현재가: MOO는 운영 개장 배치가 개장 시각에 보는 값 = 그 세션 시가. MOC는 마감 30분 전 가격이 일봉에 없어 전일 종가로만 계산한다
                    return new DcaCycleOrderStrategy.DcaRuleInputs(rule, Currency.USD, closes, balance,
                            sell ? balance.holdings() : null,
                            rule.hasIndicator(DcaIndicator.FEAR_GREED) ? fearGreed : null,
                            rule.orderType() == OrderType.MOO ? opens.get(nextSession) : null, sell ? null : balance.deposit());
                })
                .toList();
        return Optional.of(new DcaInput(dueInputs));
    }

    // 계획 기준일 = 실행일 판정과 같은 다음 세션
    @Override
    LocalDate planDate(DailyCandle candle, LocalDate nextSession) {
        return nextSession;
    }

    // 계획 결과(주문·건너뜀)를 회차 집계에 남긴다
    @Override
    Optional<CycleOrderStrategy.OrderPlan> plan(CycleOrderStrategy<?> strategy, PlanCommon common, PlanInput input,
                                                LocalDate nextSession, List<String> warnings) {
        PlanInput funded = command.cashFlowModeOrDefault() == DcaCashFlowMode.DEPOSIT_PER_ROUND
                && strategy instanceof DcaCycleOrderStrategy kernel && input instanceof DcaInput dcaInput
                ? topUpShortfall(kernel, dcaInput)
                : input;
        Optional<CycleOrderStrategy.OrderPlan> plan = strategy.planChecked(common, funded);
        recordRound(nextSession,
                plan.map(CycleOrderStrategy.OrderPlan::orders).orElse(List.of()),
                plan.map(CycleOrderStrategy.OrderPlan::skips).orElse(List.of()));
        return plan;
    }

    // 부족분 충전 — 매수 주문은 예수금이 수량 × 기준가 이상이면 지정가를 낮춰 계획 수량을 낸다(수량 지키기)
    // 예수금 제한 없이 판정해 낼 수 있는 매수 주문의 필요 금액을 구하고, 모자란 만큼 더 입금한 뒤 원장 예수금으로 다시 판정한다
    // 필요 금액 = 수량 × 기준가(센트 올림). 마감(MOC) 매수가 함께 있으면 개장(MOO) 매수는 캡가로 잡는다 — 개장이 캡가까지 먼저 쓰고 남은 돈으로 마감을 판정하기 때문
    // 회차 금액 입금만으로 대개 충분해 충전은 기준가가 회차 금액을 정확히 나누지 못하는 센트 올림 정도만 남는다(개장·마감 매수가 겹치는 날은 개장 금액의 5%까지)
    // (조건 미충족·결측 규칙은 필요 금액이 없어 충전하지 않는다 — 회차 금액 입금은 prepareDay가 일정대로 한다)
    private DcaInput topUpShortfall(DcaCycleOrderStrategy kernel, DcaInput input) {
        BigDecimal openAtCap = BigDecimal.ZERO;   // 개장 매수 — 수량 × 캡가(예수금이 넉넉할 때 잡는 금액)
        BigDecimal openAtBasis = BigDecimal.ZERO; // 개장 매수 — 수량 × 기준가
        BigDecimal closeAtBasis = BigDecimal.ZERO; // 마감 매수 — 수량 × 기준가
        for (DcaCycleOrderStrategy.DcaRuleInputs in : input.dueRules()) {
            if (in.rule().direction() != BUY) continue;
            if (kernel.decideRule(withCash(in, UNLIMITED_CASH), BigDecimal.ZERO) instanceof DcaRuleDecision.Planned p) {
                BigDecimal atBasis = p.quantity().multiply(DcaCycleOrderStrategy.lowestBuyLimit(p.referencePrice()));
                if (in.rule().timing() == OrderTiming.AT_OPEN) {
                    openAtCap = openAtCap.add(p.quantity().multiply(p.limitPrice())); // 예수금 제한이 없어 지정가 = 캡가
                    openAtBasis = openAtBasis.add(atBasis);
                } else {
                    closeAtBasis = closeAtBasis.add(atBasis);
                }
            }
        }
        BigDecimal required = closeAtBasis.signum() > 0 ? openAtCap.add(closeAtBasis) : openAtBasis;
        BigDecimal shortfall = required.subtract(balance.deposit());
        if (shortfall.signum() <= 0) return input;
        deposit(shortfall);
        topUpRounds++;
        topUpAmount = topUpAmount.add(shortfall);
        return new DcaInput(input.dueRules().stream()
                .map(in -> in.rule().direction() == BUY ? withCash(in, balance.deposit()) : in)
                .toList());
    }

    private DcaCycleOrderStrategy.DcaRuleInputs withCash(DcaCycleOrderStrategy.DcaRuleInputs in, BigDecimal cash) {
        return new DcaCycleOrderStrategy.DcaRuleInputs(in.rule(), in.currency(), in.closes(), balance,
                in.sellableAfterReserved(), in.fearGreed(), in.currentPrice(), cash);
    }

    // 시작일 직전 세션에 계획 — 시작일이 실행일인 회차가 빠지지 않게 첫 캔들에 체결할 주문을 미리 만든다
    @Override
    Optional<DailyCandle> planOnlyCandle() {
        return Optional.ofNullable(inputs.planOnlyCandle());
    }

    @Override
    void finish(List<String> warnings) {
        dataGaps.flush(warnings);
        if (topUpRounds > 0) {
            warnings.add("회차 금액만으로는 계획 수량을 낼 수 없어 "
                    + topUpRounds + "회 회차에 부족분 총 " + topUpAmount.setScale(Currency.USD.amountScale(), HALF_UP).toPlainString()
                    + "달러를 더 입금했습니다(입금 합계·원금에 포함).");
        }
    }

    // 회차 입금 — 원장 예수금과 원금에 같이 더한다(TWR은 원금 증감을 흐름으로 뺀다)
    private void deposit(BigDecimal amount) {
        if (amount.signum() <= 0) return;
        balance = balance.withDeposit(balance.deposit().add(amount));
        principal = principal.add(amount);
        totalDeposited = totalDeposited.add(amount);
    }

    // 회차 판정 결과 집계 — 데이터 결측은 날짜 범위까지 기록해 경고 1건으로 요약한다
    private void recordRound(LocalDate session, List<PlannedOrder> orders, List<DcaRuleDecision.Skipped> skips) {
        for (PlannedOrder order : orders) {
            orderedCount++;
            tally(DcaRule.ruleKeyOf(order.orderLeg())).ordered++;
        }
        for (DcaRuleDecision.Skipped skip : skips) {
            skipCounts.merge(skip.reason(), 1, Integer::sum);
            tally(skip.ruleKey()).skipped++;
            if (skip.reason() == DcaSkipReason.DATA_UNAVAILABLE) dataGaps.record(session);
        }
    }

    private RuleTally tally(String ruleKey) {
        return ruleTallies.computeIfAbsent(ruleKey, k -> new RuleTally());
    }

    // 규칙 1개의 누계 — 회차마다 증가하는 가변 카운터
    private static final class RuleTally {
        int ordered; // 주문 수
        int filled;  // 체결 수
        int skipped; // 건너뜀 수
    }

    // 체결 반영 + 체결 집계 — 체결의 orderLeg("DCA_" + ruleKey)로 규칙을 찾는다
    @Override
    void applyFills(List<SimulatedFill> fills) {
        super.applyFills(fills);
        for (SimulatedFill f : fills) {
            filledCount++;
            tally(DcaRule.ruleKeyOf(f.orderLeg())).filled++;
            if (f.direction() == BUY) {
                buyAmount = buyAmount.add(f.amount());
                buyQuantity += f.shares();
            }
        }
    }

    // 최종 집계 — 원금 대비 수익률은 마지막 포인트(총자산·원금) 기준
    DcaBacktestStats stats(BacktestPoint last) {
        BigDecimal principalReturnRate = last.principal().signum() > 0
                ? ReturnMetrics.cumulativeReturn(ReturnMetrics.normalize(last.totalAsset(), last.principal()))
                : null;
        BigDecimal averageBuyPrice = buyQuantity > 0
                ? buyAmount.divide(BigDecimal.valueOf(buyQuantity), Currency.USD.amountScale(), HALF_UP)
                : null;
        int skipped = skipCounts.values().stream().mapToInt(Integer::intValue).sum();
        List<DcaBacktestStats.SkipCount> skips = skipCounts.entrySet().stream()
                .map(e -> new DcaBacktestStats.SkipCount(e.getKey(), e.getValue()))
                .toList();
        List<DcaRule> rules = command.config().rules();
        List<DcaBacktestStats.RuleStats> ruleStats = new ArrayList<>();
        for (int i = 0; i < rules.size(); i++) {
            RuleTally t = ruleTallies.getOrDefault(rules.get(i).ruleKey(), new RuleTally());
            ruleStats.add(new DcaBacktestStats.RuleStats(i + 1, t.ordered, t.filled, t.skipped));
        }
        return new DcaBacktestStats(command.cashFlowModeOrDefault(), principalReturnRate, totalDeposited,
                balance.deposit().setScale(Currency.USD.amountScale(), HALF_UP),
                buyAmount.setScale(Currency.USD.amountScale(), HALF_UP), buyQuantity, averageBuyPrice,
                orderedCount + skipped, orderedCount, filledCount, orderedCount - filledCount, skips, ruleStats);
    }

    // 지표용 종가 창 — 운영 DcaPlanInputCollector와 같은 250봉. 배당 수정(ALL) 종가를 그날 분할 수정 종가 비율로 맞춘다
    // (배당 수정은 곱셈이라 D 이후 배당이 섞인 ALL 이력을 SPLIT(D) ÷ ALL(D)로 곱하면 D 시점 운영이 봤을 값이 된다)
    private static final class IndicatorWindow {
        private static final int RESCALE_SCALE = 6; // 비율 보정 종가 자릿수 — 지표 표시(2자리)보다 넉넉하게

        private final List<DailyCandle> candles;          // 배당 수정 일봉(날짜 오름차순)
        private final Map<LocalDate, Integer> indexByDate; // 날짜 → candles 인덱스

        IndicatorWindow(List<DailyCandle> candles) {
            this.candles = candles;
            this.indexByDate = new HashMap<>();
            for (int i = 0; i < candles.size(); i++) indexByDate.put(candles.get(i).date(), i);
        }

        // candle(분할 수정, 세션 D)까지의 최근 250 종가 — D 배당 수정 봉이 없으면 null(운영 피드 지연과 같은 결측)
        List<BigDecimal> closesFor(DailyCandle splitCandle) {
            Integer end = indexByDate.get(splitCandle.date());
            if (end == null) return null;
            BigDecimal adjustedClose = candles.get(end).close();
            if (adjustedClose.signum() <= 0) return null;
            int start = Math.max(0, end - DcaIndicators.CLOSE_WINDOW + 1);
            List<BigDecimal> closes = new ArrayList<>(end - start + 1);
            for (int i = start; i < end; i++) {
                closes.add(candles.get(i).close().multiply(splitCandle.close())
                        .divide(adjustedClose, RESCALE_SCALE, HALF_UP));
            }
            closes.add(splitCandle.close()); // 전일 종가는 체결·평가와 같은 분할 수정 값 그대로 — 캡 지정가 기준가
            return closes;
        }
    }
}
