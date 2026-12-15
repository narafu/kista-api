package com.kista.tradingcore.stats.application.service;

import com.kista.shared.kernel.DcaIndicator;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.broker.adapter.out.marketdata.MarketDataClient;
import com.kista.tradingcore.broker.domain.model.DailyCandleQuery;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.matching.domain.model.BootstrapPosition;
import com.kista.tradingcore.matching.domain.model.DcaRule;
import com.kista.tradingcore.matching.domain.model.DcaStrategyConfig;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import com.kista.tradingcore.stats.application.port.output.FearGreedHistoryPort;
import com.kista.tradingcore.stats.domain.backtest.BacktestEngine;
import com.kista.tradingcore.stats.domain.backtest.BacktestResult;
import com.kista.tradingcore.stats.domain.backtest.BacktestSummary;
import com.kista.tradingcore.stats.domain.backtest.DcaBacktestCommand;
import com.kista.tradingcore.stats.domain.backtest.DcaCashFlowMode;
import com.kista.tradingcore.stats.domain.backtest.DcaMarketInputs;
import com.kista.tradingcore.stats.domain.backtest.FearGreedSessions;
import com.kista.tradingcore.stats.domain.model.DailyCandle;
import lombok.RequiredArgsConstructor;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.IntStream;

// DCA 과거 일봉 시뮬레이션 — 계좌·소유권과 무관(로그인만 필요). 판정은 운영 DCA 커널(DcaCycleOrderStrategy)을 그대로 쓴다
@Service
@RequiredArgsConstructor
public class DcaBacktestService {

    private static final int PLAN_LOOKBACK_DAYS = 14;       // 시작일 직전 세션(첫 회차 계획용)을 찾는 달력일 — 연휴 여유
    private static final int SCHEDULE_LOOKAHEAD_DAYS = 35;  // 종료일 뒤 실행일 판정용 일봉 — 월말 규칙이 기간 끝 휴장 이월로 잘못 잡히지 않게
    private static final int INDICATOR_LOOKBACK_DAYS = 400; // 지표 워밍업 달력일 — 250봉(DcaIndicators.CLOSE_WINDOW)을 덮는다
    private static final String FILL_MODEL_WARNING =
            "체결은 일봉으로 판정합니다. 장 시작 시장가(MOO) 주문은 시가, 장 마감 시장가(MOC) 주문은 종가로 체결하고, "
                    + "매수는 운영처럼 기준가의 1.05배 지정가를 넘으면 체결하지 않습니다. 부분 체결은 반영하지 않습니다.";
    private static final String REFERENCE_PRICE_WARNING =
            "운영은 매수 기준가를 전일 종가와 주문 시점 현재가 중 큰 값으로 잡지만, 백테스트는 장중 현재가가 없어 전일 종가로 계산합니다.";
    private static final String FEAR_GREED_WARNING =
            "공포탐욕지수는 운영에 저장된 정수 값으로 판정해, 소수 둘째 자리까지 보는 운영과 기준값 근처에서 결과가 다를 수 있습니다.";
    private static final String DEPOSIT_WARNING =
            "회차마다 입금한 금액은 원금에 더해집니다. 누적 수익률·연평균 수익률·최대 낙폭은 입금을 뺀 시간가중수익률이고, "
                    + "넣은 돈 대비 결과는 원금 대비 수익률로 봅니다.";

    private final MarketDataClient marketData;              // 과거 일봉 조달 (공용 시세)
    private final Clock clock;                               // 미정산 당일 봉을 빼는 to 클램프 기준
    private final CycleOrderStrategies cycleOrderStrategies; // 전략 capability 라우터 (엔진에 그대로 위임)
    private final MarketCalendarPort marketCalendarPort;     // 조회한 일봉 밖 날짜의 개장 여부 — 실행일 판정 보완
    private final FearGreedHistoryPort fearGreedHistoryPort; // 공포탐욕 조건용 CNN 스냅샷 이력 (root market 구현)

    public BacktestResult run(DcaBacktestCommand input) {
        DcaBacktestCommand command = withRuleKeys(input);
        validate(command);

        LocalDate latestAllowed = LocalDate.now(clock.withZone(TimeZones.NY)).minusDays(1); // 진행 중인 당일 봉 배제
        LocalDate to = command.to().isAfter(latestAllowed) ? latestAllowed : command.to();
        if (command.from().isAfter(to)) {
            throw new IllegalArgumentException("해당 기간의 과거 일봉 데이터가 없습니다.");
        }
        // 체결·평가는 분할 수정 — 시작일 직전 세션(계획 전용)과 종료일 뒤(실행일 판정 전용)까지 한 번에 받는다
        LocalDate splitTo = min(to.plusDays(SCHEDULE_LOOKAHEAD_DAYS), latestAllowed);
        List<DailyCandle> split = candles(command, command.from().minusDays(PLAN_LOOKBACK_DAYS), splitTo, DailyCandleQuery.Adjustment.SPLIT);
        List<DailyCandle> simulated = split.stream().filter(c -> !c.date().isBefore(command.from()) && !c.date().isAfter(to)).toList();
        if (simulated.isEmpty()) {
            throw new IllegalArgumentException("해당 기간의 과거 일봉 데이터가 없습니다.");
        }
        DailyCandle planOnly = split.stream().filter(c -> c.date().isBefore(command.from())).reduce((a, b) -> b).orElse(null);
        // 지표는 운영처럼 배당 수정 — 시작일 전 워밍업 포함
        List<DailyCandle> indicator = candles(command, command.from().minusDays(INDICATOR_LOOKBACK_DAYS), to, DailyCandleQuery.Adjustment.ALL);

        DcaMarketInputs inputs = new DcaMarketInputs(indicator, planOnly,
                fearGreedBySession(command, planOnly, simulated), isOpen(split, indicator, splitTo));
        BacktestEngine.Output output = new BacktestEngine(cycleOrderStrategies).runDca(simulated, command, inputs);

        List<String> warnings = new ArrayList<>(output.warnings()); // 엔진 경고를 앞, 항상 붙는 안내를 뒤로
        warnings.add(FILL_MODEL_WARNING);
        warnings.add(REFERENCE_PRICE_WARNING);
        warnings.add(BacktestSummaries.COST_WARNING);
        if (command.config().hasIndicator(DcaIndicator.FEAR_GREED)) warnings.add(FEAR_GREED_WARNING);
        if (output.dca().totalDeposited().signum() > 0) warnings.add(DEPOSIT_WARNING);

        // 시드 0에서 입금으로 시작할 수 있어 연쇄 지수를 쓴다 — 자산이 양수인 구간은 시드 전략과 같은 값
        BacktestSummary summary = BacktestSummaries.summarize(output, BacktestSummaries.chainLinkedIndices(output.points()));
        return new BacktestResult(output.points(), summary, output.cycleStartDates(), List.copyOf(warnings), output.dca());
    }

    // 공포탐욕 조건을 쓸 수 있는 가장 이른 시작일 — 이력 첫날 장 마감 값을 다음 세션부터 쓸 수 있다. 이력이 없으면 null
    public @Nullable LocalDate fearGreedStartDate() {
        Instant earliest = fearGreedHistoryPort.earliest();
        return earliest == null ? null : LocalDate.ofInstant(earliest, TimeZones.NY).plusDays(1);
    }

    // --- 검증 (전부 IllegalArgumentException → ProblemDetailExceptionHandler 400) ---

    // 요청 규칙엔 키가 없다 — 주문 leg·규칙별 집계 키로 쓸 "rule-N"(입력 순서)을 붙인다
    private static DcaBacktestCommand withRuleKeys(DcaBacktestCommand command) {
        if (command.config() == null) throw new IllegalArgumentException("DCA 규칙은 필수입니다.");
        List<DcaRule> rules = command.config().rules();
        DcaStrategyConfig keyed = new DcaStrategyConfig(IntStream.range(0, rules.size())
                .mapToObj(i -> rules.get(i).withRuleKey("rule-" + (i + 1))).toList());
        return new DcaBacktestCommand(command.ticker(), command.from(), command.to(), command.seed(),
                command.initialHoldings(), command.initialAvgPrice(), command.cashFlowMode(), keyed);
    }

    private void validate(DcaBacktestCommand command) {
        if (!StrategyType.DCA.availableTickers().contains(command.ticker())) {
            throw new IllegalArgumentException("이 전략이 지원하지 않는 종목입니다.");
        }
        if (command.seed() != null && command.seed().signum() < 0) {
            throw new IllegalArgumentException("예수금은 0 이상이어야 합니다.");
        }
        int holdings = BootstrapPosition.validate(command.initialHoldings() == null ? null : BigDecimal.valueOf(command.initialHoldings()),
                command.initialAvgPrice()).intValueExact(); // 정수 보유
        if (command.from().isAfter(command.to())) {
            throw new IllegalArgumentException("시작일이 종료일보다 늦을 수 없습니다.");
        }
        boolean hasSeed = command.seedOrZero().signum() > 0;
        boolean hasBuyRule = command.config().rules().stream().anyMatch(r -> r.direction() == OrderDirection.BUY);
        // 회차마다 입금이면 매수 규칙이 돈을 넣는다 — 시드·보유 없이도 시작할 수 있다
        boolean deposits = command.cashFlowModeOrDefault() == DcaCashFlowMode.DEPOSIT_PER_ROUND && hasBuyRule;
        if (!hasSeed && holdings <= 0 && !deposits) {
            throw new IllegalArgumentException("예수금 또는 기존 보유(수량·평균단가) 중 하나는 있어야 합니다.");
        }
        if (command.config().hasIndicator(DcaIndicator.FEAR_GREED)) {
            LocalDate start = fearGreedStartDate();
            if (start == null) {
                throw new IllegalArgumentException("공포탐욕지수 이력이 없어 공포탐욕 조건은 백테스트할 수 없습니다.");
            }
            // 이력 전 구간을 조용히 건너뛰면 결과가 왜곡된다 — 사용자 결정(2026-12-15)으로 막는다
            if (command.from().isBefore(start)) {
                throw new IllegalArgumentException("공포탐욕 조건이 있으면 시작일은 " + start + " 이후여야 합니다.");
            }
        }
    }

    // --- 시장 입력 조달 ---

    private List<DailyCandle> candles(DcaBacktestCommand command, LocalDate from, LocalDate to, DailyCandleQuery.Adjustment adjustment) {
        return marketData.dailyCandles(command.ticker().name(), DailyCandleQuery.range(from, to, adjustment)).stream()
                .map(bar -> new DailyCandle(bar.date(), bar.open(), bar.high(), bar.low(), bar.close()))
                .toList();
    }

    // 계획일(직전 세션·시뮬레이션 세션) → 그 장 마감 뒤 다음 개장 배치 전 공포탐욕지수 — 조건이 없으면 조회하지 않는다
    private Map<LocalDate, BigDecimal> fearGreedBySession(DcaBacktestCommand command, @Nullable DailyCandle planOnly,
                                                          List<DailyCandle> simulated) {
        if (!command.config().hasIndicator(DcaIndicator.FEAR_GREED)) return Map.of();
        List<LocalDate> planDays = new ArrayList<>();
        List<LocalDate> nextSessions = new ArrayList<>();
        if (planOnly != null) {
            planDays.add(planOnly.date());
            nextSessions.add(simulated.getFirst().date());
        }
        for (int i = 0; i + 1 < simulated.size(); i++) {
            planDays.add(simulated.get(i).date());
            nextSessions.add(simulated.get(i + 1).date());
        }
        if (planDays.isEmpty()) return Map.of();
        return FearGreedSessions.bySession(fearGreedHistoryPort.findSince(FearGreedSessions.closeOf(planDays.getFirst())),
                planDays, nextSessions);
    }

    // 실행일 판정용 개장 여부 — 받은 일봉 날짜가 곧 개장일(DB 캘린더가 없는 과거도 판정), 그 뒤는 시장 캘린더
    private Predicate<LocalDate> isOpen(List<DailyCandle> split, List<DailyCandle> indicator, LocalDate fetchedUntil) {
        Set<LocalDate> sessions = new HashSet<>();
        split.forEach(c -> sessions.add(c.date()));
        indicator.forEach(c -> sessions.add(c.date()));
        return date -> date.isAfter(fetchedUntil) ? marketCalendarPort.isUsSessionOpen(date) : sessions.contains(date);
    }

    private static LocalDate min(LocalDate a, LocalDate b) {
        return a.isBefore(b) ? a : b;
    }
}
