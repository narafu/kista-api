package com.kista.tradingcore.stats.domain.backtest;

import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.stats.domain.model.DailyCandle;
import com.kista.tradingcore.stats.domain.model.ReturnMetrics;
import com.kista.tradingcore.broker.domain.model.Execution;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBase;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.model.InfinitePosition;
import com.kista.tradingcore.matching.domain.model.StrategyVrDetail;
import com.kista.tradingcore.matching.domain.model.VrPosition;
import com.kista.shared.kernel.DcaIndicator;
import com.kista.shared.kernel.DcaSkipReason;
import com.kista.tradingcore.matching.domain.model.DcaIndicators;
import com.kista.tradingcore.matching.domain.model.DcaRule;
import com.kista.tradingcore.matching.domain.model.DcaRuleDecision;
import com.kista.tradingcore.matching.domain.strategy.DcaCycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.DcaSchedule;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.PrivacyValuationException;
import com.kista.tradingcore.matching.domain.strategy.PriceCapPolicy;
import com.kista.tradingcore.trading.domain.creation.VrRampParams;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.kista.shared.kernel.OrderDirection.BUY;
import static java.math.RoundingMode.HALF_UP;
import com.kista.tradingcore.trading.domain.model.CycleRestartPolicy;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyDefaults;

// 백테스트 시뮬레이션 엔진 — 일봉을 하루씩 진행하며 기존 전략 순수 함수를 올바른 순서로 호출한다
// 새 매매 수식은 하나도 만들지 않는다: 주문 생성·V값 갱신·가격 캡·램프는 전부 matching/domain/strategy·matching/domain/model에 위임
// domain 레이어는 Spring 빈 금지(HexagonalArchitectureTest) — 평범한 생성자 주입
public class BacktestEngine {

    // 리버스모드 별지점 산출에 쓰는 최근 종가 개수 — 운영 CycleOrderComputer.STAR_POINT_WINDOW와 동일
    private static final int STAR_POINT_WINDOW = 5;

    private final CycleOrderStrategies strategies;

    public BacktestEngine(CycleOrderStrategies strategies) {
        this.strategies = strategies;
    }

    // 엔진 내부 조립 결과 — cagr/mdd 등 지표 계산과 최종 응답 조립은 BacktestService 몫
    public record Output(
            List<BacktestPoint> points, // 일별 자산 곡선
            int tradeCount,             // 체결 건수 누계
            int cycleCount,             // 진행된 사이클 수 (롤오버 포함, 진행 중 사이클 포함)
            List<LocalDate> cycleStartDates, // 두 번째 사이클부터 각 사이클 시작일 — 개수 = cycleCount - 1
            List<String> warnings,      // 시뮬레이션 중 발생한 경고
            DcaBacktestStats dca        // DCA 전용 집계 — 그 외 전략은 null
    ) {
        // DCA 외 전략용 — DCA 집계 없음
        public Output(List<BacktestPoint> points, int tradeCount, int cycleCount, List<LocalDate> cycleStartDates, List<String> warnings) {
            this(points, tradeCount, cycleCount, cycleStartDates, warnings, null);
        }
    }

    // candles는 command.from()~to() 구간이 날짜 오름차순으로 정렬돼 들어온다고 가정한다 (조달은 호출측 책임)
    public Output run(List<DailyCandle> candles, BacktestCommand command) {
        if (candles.isEmpty()) return new Output(List.of(), 0, 0, List.of(), List.of());
        return switch (command.type()) {
            case VR -> runVr(candles, command);
            case INFINITE -> runInfinite(candles, command);
            // PRIVACY는 기준 매매표가 있어야 주문을 만들 수 있다 — 맵을 받는 3-arg 오버로드를 쓰라는 신호로 명확히 실패시킨다
            case PRIVACY -> throw new IllegalArgumentException("이 전략은 백테스트를 지원하지 않습니다.");
            // DCA는 규칙 목록·지표 입력이 필요하다 — runDca를 쓰라는 신호로 명확히 실패시킨다
            case DCA -> throw new IllegalArgumentException("DCA 백테스트는 전용 요청으로 실행해야 합니다.");
        };
    }

    // PRIVACY 전용 진입점 — 기준 매매표 조회는 DB I/O라 순수 도메인에서 못 하므로 날짜별 맵을 호출측(BacktestService)이 미리 조달한다
    // 맵에 키가 없는 날짜는 "기준 매매표 미수신"과 동일 취급 (그날 주문 없음)
    public Output run(List<DailyCandle> candles, BacktestCommand command, Map<LocalDate, PrivacyTradeBase> privacyBases) {
        if (command.type() != StrategyType.PRIVACY) return run(candles, command);
        if (candles.isEmpty()) return new Output(List.of(), 0, 0, List.of(), List.of());
        return runPrivacy(candles, command, privacyBases);
    }

    // --- 전략 공통 일봉 루프 ---

    // 전략별 하루 처리 콜백 — 체결·자산 기록이 끝난 뒤 호출돼 "내일 체결 대상" 주문을 반환한다
    @FunctionalInterface
    private interface DayPlanner {
        // nextSession: 오늘 만든 주문이 체결될 다음 세션 날짜 (마지막 캔들이면 null — 체결 기회가 없다)
        List<PlannedOrder> planFor(DailyCandle candle, LocalDate nextSession);
    }

    // 전략 무관 일봉 루프 — look-ahead 불변조건(어제 주문만 오늘 체결)을 여기 한 곳에서만 관리한다
    // 캔들 D 처리 끝에 만드는 주문은 세션 D+1에 체결된다 — 운영이 세션 S 주문을 S-1 확정 종가로 만드는 것과 같게
    // 주문 기준가(전일종가·캡 기준가)는 오늘(D) 종가를 쓴다(D 종가는 D+1 주문 시점에 이미 확정된 값이라 look-ahead가 아니다)
    private Output runDays(List<DailyCandle> candles, DayState state, List<String> warnings, StrategyType type, DayPlanner planner) {
        return runDays(candles, state, warnings, type, planner, List.of());
    }

    // initialPending: 시작일 직전 세션에 계획해 첫 캔들에 체결 판정할 주문(DCA 첫 세션 회차) — 그 외 전략은 빈 목록
    private Output runDays(List<DailyCandle> candles, DayState state, List<String> warnings, StrategyType type, DayPlanner planner,
                           List<PlannedOrder> initialPending) {
        List<BacktestPoint> points = new ArrayList<>();
        List<PlannedOrder> pending = initialPending; // 어제 생성한 주문 — 오늘 캔들로 체결 판정
        // 매수 예산 거절 연속구간 커서 — VR 보류·PRIVACY 결측요약과 동일 취지로 일별 경고 폭주를 막는다
        LocalDate rejectFrom = null;
        LocalDate rejectTo = null;
        int rejectDays = 0;

        for (int i = 0; i < candles.size(); i++) {
            DailyCandle candle = candles.get(i);
            LocalDate nextSession = i + 1 < candles.size() ? candles.get(i + 1).date() : null;

            // (1) 어제 주문을 오늘 캔들로 체결 — 오늘 만든 주문은 오늘 체결하지 않는다(look-ahead 방지 핵심 불변조건)
            // BUY는 원장 예산 검증을 통과한 지정가 이하로만 체결되므로 전략 예수금은 음수가 될 수 없다
            state.applyFills(FillSimulator.simulate(pending, candle));

            // (2) 오늘 EOD 자산 기록 — 보유분은 평단가가 아닌 종가 시장가로 평가, 현금은 전략 밖 유휴 현금까지 포함
            points.add(new BacktestPoint(candle.date(),
                    state.totalCash().add(marketValue(candle, state.balance.wholeShares())),
                    state.principal));

            // (3) 전략별 하루 처리 — 사이클 판정 후 오늘 주문 생성 + 접수 전 BUY 가격 캡 보정
            List<PlannedOrder> planned = planner.planFor(candle, nextSession);

            // (4) 접수 전 BUY 원장 예산 검증 — 운영 StrategyLedgerBudget.fit과 동일: BUY 지정가 합계(보정 주문 포함)가
            // 전략 원장 예수금을 넘으면 전략 축소안(fitBuysToBudget)을 1회 시도하고, 그래도 넘으면 BUY를 전부 거절한다
            // 유휴 현금(재투자하지 않은 수익분)은 운영처럼 예산에 넣지 않는다(마지막 캔들 주문은 체결 기회가 없어 판정 생략)
            boolean rejected = false;
            BigDecimal budget = state.balance.deposit();
            if (nextSession != null && AccountBalance.buyTotal(planned).compareTo(budget) > 0) {
                List<PlannedOrder> fitted = strategies.of(type).fitBuysToBudget(buys(planned), budget);
                rejected = fitted.isEmpty() || AccountBalance.buyTotal(fitted).compareTo(budget) > 0;
                planned = PriceCapPolicy.replaceBuysPreservingOrder(planned, rejected ? List.of() : fitted);
            }
            if (rejected) {
                if (rejectFrom == null) rejectFrom = nextSession;
                rejectTo = nextSession;
                rejectDays++;
            } else if (rejectFrom != null) {
                warnings.add(buyRejectGapWarning(rejectFrom, rejectTo, rejectDays));
                rejectFrom = null;
                rejectDays = 0;
            }
            pending = planned;
        }
        // 마지막 캔들까지 이어진 거절 구간은 루프 안에서 닫힐 기회가 없다 — 여기서 flush
        if (rejectFrom != null) warnings.add(buyRejectGapWarning(rejectFrom, rejectTo, rejectDays));
        // 마지막 pending은 체결 기회가 없어 자연히 버려진다
        return new Output(List.copyOf(points), state.tradeCount, state.cycleCount, List.copyOf(state.cycleStartDates), List.copyOf(warnings));
    }

    // 매수 예산 거절 연속구간 1건 요약(체결 세션 날짜 기준) — PrivacyState.flushMissingBaseGap과 동일 포맷 관용구
    private static String buyRejectGapWarning(LocalDate from, LocalDate to, int days) {
        return from + " ~ " + to + "(총 " + days + "일): 매수 주문 합계가 예수금을 넘어 그날 매수 주문을 모두 거절했습니다.";
    }

    // 주문 목록 중 BUY만 — 예산 축소·가격 캡 입력
    private static List<PlannedOrder> buys(List<PlannedOrder> orders) {
        return orders.stream().filter(o -> o.direction() == BUY).toList();
    }

    // 접수 전 BUY 가격 캡 보정 — 운영 BuyOrderPriceCapper.prepareForAllocation과 같은 진입점(전략별 capBuyOrders 위임)
    // 현재가 대용으로 전일 종가를 쓴다(백테스트엔 장중 재조회 현재가가 없다 — 알려진 근사). VR bootstrap·position 없음 판정은 전략 몫
    private List<PlannedOrder> applyBuyCap(StrategyType type, List<PlannedOrder> orders, BigDecimal refClose,
                                           Optional<CycleOrderStrategy.OrderPlan> plan, StrategyTicker ticker, LocalDate tradeDate) {
        BigDecimal cap = PriceCapPolicy.capFor(refClose);
        List<PlannedOrder> buyOrders = buys(orders);
        if (buyOrders.stream().noneMatch(o -> o.price().compareTo(cap) > 0)) return orders;
        List<PlannedOrder> capped = strategies.of(type).capBuyOrders(buyOrders, cap,
                plan.map(CycleOrderStrategy.OrderPlan::position).orElse(null),
                plan.map(CycleOrderStrategy.OrderPlan::vrPosition).orElse(null), ticker, tradeDate);
        return PriceCapPolicy.replaceBuysPreservingOrder(orders, capped);
    }

    // 경고 문구용 달러 금액 표기 — 천 단위 구분 + 소수 2자리
    private static String usd(BigDecimal amount) {
        return Currency.USD.display(amount);
    }

    // --- VR 경로 ---

    private Output runVr(List<DailyCandle> candles, BacktestCommand command) {
        StrategyVrDetail detail = vrDetail(command);
        VrState state = new VrState(command, detail, candles.getFirst());
        List<String> warnings = new ArrayList<>();

        return runDays(candles, state, warnings, StrategyType.VR, (candle, nextSession) -> {
            // 롤오버 판정 — 오늘 체결까지 반영한 잔고 기준으로 판정해야 오늘 새 사이클의 첫 주문이 나온다
            rolloverIfDue(state, command, detail, candle, nextSession, warnings);
            return planVrOrders(state, command, candle);
        });
    }

    // VR N주 롤오버 — 운영 VrCycleRolloverService와 동일 순서
    // (인출 반영 예수금 음수면 보류 → 조정 전 예수금으로 V′ 계산 → V′≤0이면 보류 → 입출금 반영 후 새 사이클)
    private void rolloverIfDue(VrState state, BacktestCommand command, StrategyVrDetail detail,
                               DailyCandle candle, @Nullable LocalDate nextSession, List<String> warnings) {
        LocalDate dueDate = state.rolloverBaseDate.plusWeeks(command.vrIntervalWeeks());
        // 평가 기준 캔들 = due일 이전 마지막 캔들(롤오버일) — 운영 SessionTradeDates.lastOpenOnOrBefore와 동일, 보류 후 재시도도 같은 캔들로 평가한다
        if (!candle.date().isAfter(dueDate)) state.dueEvaluationCandle = candle;
        if (!rolloverReached(dueDate, candle, nextSession)) return;
        // 보류 중 다음 롤오버일까지 왔으면 그 날짜로 기준을 옮긴다 — 밀린 주기는 한 번에 넘기고 적립·인출은 1회만(운영 VrRolloverSchedule과 동일)
        LocalDate followingDue = state.dueEvaluationCandle.date().plusWeeks(command.vrIntervalWeeks());
        if (candle.date().isAfter(state.dueEvaluationCandle.date()) && rolloverReached(followingDue, candle, nextSession)) {
            state.rolloverBaseDate = state.dueEvaluationCandle.date();
            state.rampWeeks += command.vrIntervalWeeks();
            state.dueEvaluationCandle = candle;
        }

        // 인출 반영 후 예수금이 음수면 V′ 계산 전에 보류 — 운영과 동일(예수금을 0으로 깎아 진행하지 않는다)
        if (state.balance.deposit().add(BigDecimal.valueOf(command.vrRecurringAmount())).signum() < 0) {
            state.warnHold(warnings, candle.date() + ": 인출액이 예수금을 초과해 VR 주기 갱신을 보류했습니다.");
            return;
        }

        // 램프 경과 주수 = 기준일의 일정상 주수 + 주기 — 운영 롤오버와 같이 앞당긴 롤오버일이 아닌 일정으로 세고, 사이클마다 리셋하지 않는다
        long weeks = state.rampWeeks + command.vrIntervalWeeks();
        DailyCandle evaluationCandle = state.dueEvaluationCandle;
        BigDecimal evaluation = marketValue(evaluationCandle, state.balance.wholeShares());
        BigDecimal newValue = VrPosition.nextValue(state.value, state.balance.deposit(),
                detail.gradientAt(weeks), command.vrRecurringAmount(), evaluation);

        // V′≤0이면 롤오버 보류 — 사이클을 유지해 다음 거래일에 재판정한다
        if (newValue.signum() <= 0) {
            state.warnHold(warnings, candle.date() + ": 다음 주기 목표 평가금(V)이 0 이하로 계산되어 VR 주기 갱신을 보류했습니다.");
            return;
        }

        state.applyRecurringCashFlow(command.vrRecurringAmount());
        state.value = newValue;
        // 새 사이클 시작일 = 평가 기준일(항상 실제 거래일) — 실행일을 쓰면 휴장 due일마다 N주 스케줄이 누적해서 밀린다
        state.rolloverBaseDate = evaluationCandle.date();
        state.rampWeeks = weeks;
        // 새 사이클의 poolLimit — 자본 조정까지 반영한 개장 예수금 × 램프 재계산 비율
        state.poolLimit = StrategyVrDetail.poolLimitOf(state.balance.deposit(), detail.poolLimitRateAt(weeks));
        state.poolUsed = BigDecimal.ZERO;
        state.startNextCycle(state.rolloverBaseDate);
        state.holdReason = null;
    }

    // 롤오버일 도래 — 오늘이 due일 이후거나, 다음 캔들이 due일을 넘는다(오늘이 due일 이전 마지막 거래일). 운영과 같이 비거래 due일은 직전 거래일에 미리 롤오버
    // 마지막 캔들(nextSession=null)은 다음 거래일을 모르니 due일 전이면 기다린다
    private static boolean rolloverReached(LocalDate dueDate, DailyCandle candle, @Nullable LocalDate nextSession) {
        return !candle.date().isBefore(dueDate) || (nextSession != null && nextSession.isAfter(dueDate));
    }

    // 오늘 주문 생성 — PlanContext 조립 후 기존 VrCycleOrderStrategy.plan()에 위임
    private List<PlannedOrder> planVrOrders(VrState state, BacktestCommand command, DailyCandle candle) {
        // referencePrice·currentPrice 모두 다음 세션 기준 전일종가(= 오늘 종가)로 채운다 — 백테스트엔 장중 재조회 현재가가 없다(알려진 근사)
        BigDecimal refClose = candle.close();
        CycleOrderStrategy.PlanContext.VrInputs vrInputs = new CycleOrderStrategy.PlanContext.VrInputs(
                state.value, command.vrBandWidth(), state.poolLimit, state.poolUsed,
                refClose, refClose, command.vrRecurringAmount());
        CycleOrderStrategy.PlanContext ctx = new CycleOrderStrategy.PlanContext(
                state.balance, command.ticker(), candle.date(), null, null, null, vrInputs);

        Optional<CycleOrderStrategy.OrderPlan> plan = strategies.of(StrategyType.VR).plan(ctx);
        List<PlannedOrder> orders = plan.map(CycleOrderStrategy.OrderPlan::orders).orElse(List.of());
        // 캡 재산정에는 plan()이 이미 조립해 실어 보낸 VrPosition을 그대로 재사용한다(운영 BuyOrderPriceCapper와 동일 계약)
        return applyBuyCap(StrategyType.VR, orders, refClose, plan, command.ticker(), candle.date());
    }

    // --- INFINITE 경로 ---

    private Output runInfinite(List<DailyCandle> candles, BacktestCommand command) {
        InfiniteState state = new InfiniteState(command, candles.getFirst().close());
        List<String> warnings = new ArrayList<>();

        return runDays(candles, state, warnings, StrategyType.INFINITE,
                (candle, nextSession) -> planInfiniteDay(state, command, candle, warnings));
    }

    // INFINITE 하루 처리 — 순서 고정: 별지점 윈도우 갱신 → 리버스모드 전이 → 사이클 종료 판정 → 주문 생성
    private List<PlannedOrder> planInfiniteDay(InfiniteState state, BacktestCommand command, DailyCandle candle,
                                               List<String> warnings) {
        if (state.stopped) return List.of(); // 사이클 재시작 정책(자동 시작 꺼짐)으로 매매 중단된 뒤엔 주문 없음
        // 오늘 종가는 리버스모드 여부와 무관하게 매일 윈도우에 쌓는다(사이클 스코프 — 종료 시 함께 비워짐)
        state.pushClose(candle.close());

        // 리버스모드 전이 — 오늘 체결까지 반영한 잔고와 오늘 종가로 판정(운영 CyclePositionPersistor.computeNewReverseMode와 동일 타이밍)
        state.applyReverseModeTransition(command.ticker(), candle.close());

        // 청산(어제 보유>0 → 오늘 0) 판정은 반드시 주문 생성 전 — 오늘 주문은 새 사이클의 0회차 주문이어야 한다
        if (state.balance.wholeShares() == 0 && state.prevDayHoldings > 0) {
            if (!state.restartCycle(command.cycleRestart(), candle, warnings)) return List.of();
            state.resetReverseMode();
        }
        // 주문 생성은 보유수량을 바꾸지 않으므로 여기서 "오늘 종료 시점 보유수량"을 확정해도 안전하다(모든 분기 공통 통과 지점)
        state.prevDayHoldings = state.balance.wholeShares();

        return planInfiniteOrders(state, command, candle);
    }

    // 오늘 주문 생성 — PlanContext 조립 후 기존 InfiniteCycleOrderStrategy.plan()에 위임
    private List<PlannedOrder> planInfiniteOrders(InfiniteState state, BacktestCommand command, DailyCandle candle) {
        // 다음 세션 기준 전일종가 = 오늘 종가 — 0회차 평단 대용가·캡 기준가 공용
        BigDecimal refClose = candle.close();
        CycleOrderStrategy.PlanContext.InfiniteInputs infiniteInputs = new CycleOrderStrategy.PlanContext.InfiniteInputs(
                state.divisionCount, refClose, state.starPointPrice(), state.reverseMode, state.isFirstReverseDay);
        CycleOrderStrategy.PlanContext ctx = new CycleOrderStrategy.PlanContext(
                state.balance, command.ticker(), candle.date(), null, infiniteInputs, null, null);

        Optional<CycleOrderStrategy.OrderPlan> plan = strategies.of(StrategyType.INFINITE).plan(ctx);
        List<PlannedOrder> orders = plan.map(CycleOrderStrategy.OrderPlan::orders).orElse(List.of());
        // 리버스모드 쿼터매수도 운영과 같은 capBuyOrders 규칙으로 캡 재산정된다
        return applyBuyCap(StrategyType.INFINITE, orders, refClose, plan, command.ticker(), candle.date());
    }

    // --- PRIVACY 경로 ---

    private Output runPrivacy(List<DailyCandle> candles, BacktestCommand command,
                              Map<LocalDate, PrivacyTradeBase> privacyBases) {
        PrivacyState state = new PrivacyState(command, candles.getFirst().close());
        List<String> warnings = new ArrayList<>();

        Output output = runDays(candles, state, warnings, StrategyType.PRIVACY,
                (candle, nextSession) -> planPrivacyDay(state, command, privacyBases, candle, nextSession, warnings));

        // 마지막 캔들까지 이어진 결측 구간은 루프 안에서 닫힐 기회가 없다 — 여기서 flush하고 warnings를 다시 담는다
        state.flushMissingBaseGap(warnings);
        return new Output(output.points(), output.tradeCount(), output.cycleCount(), output.cycleStartDates(), List.copyOf(warnings));
    }

    // PRIVACY 하루 처리 — 사이클 종료 판정(endsCycleOnLiquidation=true, 리버스모드 없음) 후 주문 생성
    private List<PlannedOrder> planPrivacyDay(PrivacyState state, BacktestCommand command,
                                       Map<LocalDate, PrivacyTradeBase> privacyBases, DailyCandle candle,
                                       LocalDate nextSession, List<String> warnings) {
        if (state.stopped) return List.of(); // 사이클 재시작 정책(자동 시작 꺼짐)으로 매매 중단된 뒤엔 주문 없음
        // 청산(어제 보유>0 → 오늘 0) 판정은 반드시 주문 생성 전 — 오늘 주문은 새 사이클 개장 자산(cycleStartAmount) 기준이어야 한다
        if (state.balance.wholeShares() == 0 && state.prevDayHoldings > 0
                && !state.restartCycle(command.cycleRestart(), candle, warnings)) {
            return List.of();
        }
        // 주문 생성은 보유수량을 바꾸지 않으므로 여기서 "오늘 종료 시점 보유수량"을 확정해도 안전하다
        state.prevDayHoldings = state.balance.wholeShares();

        return planPrivacyOrders(state, command, privacyBases, candle, nextSession, warnings);
    }

    // 다음 세션 주문 생성 — PlanContext 조립 후 기존 PrivacyCycleOrderStrategy.plan()에 위임
    // 배수(multiple = 우리 자산 ÷ FIDA 자산, 전일종가 기준)는 PrivacyStrategy가 내부에서 산출한다 — 여기서 재계산하지 않는다
    // privacyBases 키는 기준표가 적용되는 세션 날짜다 — 오늘 만든 주문은 다음 세션에 체결되므로 다음 세션의 기준표를 쓴다
    // (첫 캔들 세션은 그 전날 계획 단계가 없어 매매 없음 — 운영도 등록 다음 배치부터 주문한다)
    private List<PlannedOrder> planPrivacyOrders(PrivacyState state, BacktestCommand command,
                                          Map<LocalDate, PrivacyTradeBase> privacyBases, DailyCandle candle,
                                          LocalDate nextSession, List<String> warnings) {
        if (nextSession == null) return List.of(); // 마지막 캔들 — 체결될 세션이 없다
        PrivacyTradeBase base = privacyBases.get(nextSession); // 없으면 null — plan()이 스스로 Optional.empty()를 낸다

        // 결측은 구간 단위로 1건만 요약 기록(세션 날짜 기준) — 데이터 시작일 이전 구간이 수백 일 이어져도 경고가 폭주하지 않는다
        if (base == null) state.recordMissingBase(nextSession);
        else state.flushMissingBaseGap(warnings);

        // 오늘 종가 = 다음 세션 기준 전일종가라 look-ahead 아님 — 배수 평가가격(valuationPrice)으로 쓴다
        BigDecimal refClose = candle.close();
        CycleOrderStrategy.PlanContext.PrivacyInputs privacyInputs =
                new CycleOrderStrategy.PlanContext.PrivacyInputs(
                        refClose, base == null ? null : base.toPlan(), refClose);
        CycleOrderStrategy.PlanContext ctx = new CycleOrderStrategy.PlanContext(
                state.balance, command.ticker(), candle.date(), null, null, privacyInputs, null);

        Optional<CycleOrderStrategy.OrderPlan> plan;
        try {
            plan = strategies.of(StrategyType.PRIVACY).plan(ctx);
        } catch (PrivacyValuationException e) {
            // 자산 무효 세션은 주문 없이 경고만 남기고 다음 세션으로 진행
            warnings.add("%s PRIVACY 배수 산출 불가 — 주문 없음: %s".formatted(nextSession, e.getMessage()));
            return List.of();
        }
        List<PlannedOrder> orders = plan.map(CycleOrderStrategy.OrderPlan::orders).orElse(List.of());
        // PRIVACY 캡은 cap 초과 BUY의 가격만 치환한다(수량 재산정 없음) — 운영 PrivacyCycleOrderStrategy.capBuyOrders
        return applyBuyCap(StrategyType.PRIVACY, orders, refClose, plan, command.ticker(), candle.date());
    }

    // --- DCA 경로 ---

    // DCA 전용 진입점 — 규칙 목록·현금 흐름 방식·지표/공포탐욕 입력이 있어 run()과 분리했다
    // candles는 command.from()~to() 분할 수정 일봉(체결·평가용), 지표는 inputs의 배당 수정 일봉을 비율 보정해 쓴다
    public Output runDca(List<DailyCandle> candles, DcaBacktestCommand command, DcaMarketInputs inputs) {
        if (candles.isEmpty()) return new Output(List.of(), 0, 0, List.of(), List.of());
        DcaState state = new DcaState(command, candles.getFirst().close());
        List<String> warnings = new ArrayList<>();
        IndicatorWindow window = new IndicatorWindow(inputs.indicatorCandles());
        DayPlanner planner = (candle, nextSession) -> planDcaDay(state, command, inputs, window, candle, nextSession);

        // 시작일 직전 세션에 계획 — 시작일이 실행일인 회차가 빠지지 않게 첫 캔들에 체결할 주문을 미리 만든다
        List<PlannedOrder> initialPending = inputs.planOnlyCandle() == null ? List.of()
                : planner.planFor(inputs.planOnlyCandle(), candles.getFirst().date());
        Output output = runDays(candles, state, warnings, StrategyType.DCA, planner, initialPending);

        state.flushDataGap(warnings);
        BacktestPoint last = output.points().getLast();
        return new Output(output.points(), output.tradeCount(), output.cycleCount(), output.cycleStartDates(),
                List.copyOf(warnings), state.stats(command, last));
    }

    // DCA 하루 처리 — 다음 세션이 실행일인 규칙만 판정한다(운영 배치와 같은 순서: 실행일 → 입력 수집 → plan)
    // 캔들 D 종가까지의 지표·D 장 마감 뒤 공포탐욕지수로 세션 N(nextSession) 주문을 만든다 — 운영 N 배치가 보는 값과 같다
    private List<PlannedOrder> planDcaDay(DcaState state, DcaBacktestCommand command, DcaMarketInputs inputs,
                                          IndicatorWindow window, DailyCandle candle, LocalDate nextSession) {
        if (nextSession == null) return List.of(); // 마지막 캔들 — 체결될 세션이 없다
        List<DcaRule> due = command.config().rules().stream()
                .filter(rule -> DcaSchedule.isExecutionDay(nextSession, rule, inputs.isOpen()))
                .toList();
        if (due.isEmpty()) return List.of();

        // 회차마다 입금 — 실행일인 매수 규칙 금액 합계를 계획 전에 원장에 넣는다(조건 미충족이어도 입금은 일정대로)
        if (command.cashFlowModeOrDefault() == DcaCashFlowMode.DEPOSIT_PER_ROUND) {
            state.deposit(due.stream()
                    .filter(rule -> rule.direction() == BUY)
                    .map(rule -> rule.sizing().amount())
                    .reduce(BigDecimal.ZERO, BigDecimal::add));
        }

        List<BigDecimal> closes = window.closesFor(candle); // 결측이면 null — 커널이 DATA_UNAVAILABLE로 건너뛴다
        BigDecimal fearGreed = inputs.fearGreed().get(candle.date());
        List<DcaCycleOrderStrategy.DcaRuleInputs> dueInputs = due.stream()
                .map(rule -> {
                    boolean sell = rule.direction() == OrderDirection.SELL;
                    // 백테스트엔 기존 예약 주문·체결 전 약정·장중 현재가가 없다 — 상한은 원장 그대로, 기준가는 전일 종가
                    return new DcaCycleOrderStrategy.DcaRuleInputs(rule, Currency.USD, closes, state.balance,
                            sell ? state.balance.holdings() : null,
                            rule.hasIndicator(DcaIndicator.FEAR_GREED) ? fearGreed : null,
                            null, sell ? null : state.balance.deposit());
                })
                .toList();
        CycleOrderStrategy.PlanContext ctx = new CycleOrderStrategy.PlanContext(state.balance, command.ticker(), nextSession,
                null, null, null, null, new CycleOrderStrategy.PlanContext.DcaPlanInputs(dueInputs));

        Optional<CycleOrderStrategy.OrderPlan> plan = strategies.of(StrategyType.DCA).plan(ctx);
        List<PlannedOrder> orders = plan.map(CycleOrderStrategy.OrderPlan::orders).orElse(List.of());
        List<DcaRuleDecision.Skipped> skips = plan.map(CycleOrderStrategy.OrderPlan::skips).orElse(List.of());
        state.recordRound(nextSession, orders, skips);
        // 가격 캡 재보정 없음 — 운영 DCA도 계획 시점 캡가 고정(fixesPricesAtPlan)
        return orders;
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

    // --- 전략 공통 헬퍼 ---

    // VR 상세 — 램프 8파라미터는 운영 전략 등록과 같은 기본값 표로 정규화된 값(BacktestCommand.vrRamp())을 그대로 쓴다
    private static StrategyVrDetail vrDetail(BacktestCommand command) {
        VrRampParams ramp = command.vrRamp();
        return new StrategyVrDetail(null, command.vrIntervalWeeks(), command.vrBandWidth(),
                command.vrRecurringAmount(), ramp.initialGradient(), ramp.gGraceWeeks(), ramp.gStepWeeks(),
                ramp.gMax(), ramp.initialPoolLimitRate(), ramp.pGraceWeeks(), ramp.pStepWeeks(), ramp.poolLimitFloor());
    }

    // 초기 V값 — 운영 VrRegistration.resolve()와 동일 우선순위: 직접 입력(>0)이 있으면 그 값,
    // 없으면 보유분 평가금(시작 시점 시장가 × 보유수량). 등록 시점 전일종가 대신 첫 캔들 종가로 근사한다(PrivacyState와 동일 근사)
    // 보유분이 없으면 0 — VrStrategy bootstrap 경로로 첫 포지션을 만든다
    public static BigDecimal initialVrValue(BacktestCommand command, BigDecimal day0Close) {
        BigDecimal explicit = command.vrInitialValue();
        return explicit != null && explicit.signum() > 0 ? explicit : initialStockValue(command, day0Close);
    }

    // 시작 보유분 시장가 평가금 = 첫 캔들 종가 × 보유수량 (보유 없으면 0)
    public static BigDecimal initialStockValue(BacktestCommand command, BigDecimal day0Close) {
        return stockValue(command.initialHoldings() != null ? command.initialHoldings() : 0, day0Close);
    }

    // 보유분 평가금 = 종가 × 보유수량 (보유 없으면 0) — 금액 자릿수로 반올림
    private static BigDecimal stockValue(int holdings, BigDecimal close) {
        return holdings > 0
                ? close.multiply(BigDecimal.valueOf(holdings)).setScale(Currency.USD.amountScale(), HALF_UP)
                : BigDecimal.ZERO;
    }

    // 보유분 시장가 평가액 = 종가 × 보유수량
    private static BigDecimal marketValue(DailyCandle candle, int holdings) {
        return candle.close().multiply(BigDecimal.valueOf(holdings));
    }

    // 전략 공통 루프 상태 — 잔고·원금·집계 카운터. 전략별 상태는 서브클래스가 얹는다
    private static class DayState {
        AccountBalance balance;   // 현재 잔고
        BigDecimal principal;     // 원금 (시드 + 시작 보유분 평가금 + 실제 반영된 적립/인출 누계)
        BigDecimal idleCash = BigDecimal.ZERO; // 전략 밖 유휴 현금 — 재시작 때 재투자하지 않은 수익분(평가금엔 포함)
        BigDecimal cycleStartAmount; // 현재 사이클 시작 금액 — 운영 StrategyCycle.startAmount(개장 예수금 + 개장 보유분 시장가)
        boolean stopped;          // 재시작 정책(자동 시작 꺼짐·새 시드 1주 미만)으로 매매를 멈췄는지
        int tradeCount;           // 체결 건수 누계
        int cycleCount = 1;       // 진행된 사이클 수
        final List<LocalDate> cycleStartDates = new ArrayList<>(); // 두 번째 사이클부터 각 사이클 시작일

        // 중간부터 시작 — initialHoldings>0이면 avgPrice를 평단가로 두고 시작 보유분을 잔고에 반영한다
        // 원금·사이클 시작 금액의 보유분은 첫 캔들 종가 평가금 — 수익률 기준(첫 포인트 총자산)과 같은 기준이다
        // (운영 startAmount는 등록 시점 시장가지만 백테스트엔 그 조회가 없어 첫 캔들 종가로 근사)
        DayState(BacktestCommand command, BigDecimal day0Close) {
            this(command.seedOrZero(), command.initialHoldings() != null ? command.initialHoldings() : 0,
                    command.initialAvgPrice(), day0Close);
        }

        // 커맨드 종류와 무관한 공통 시작 잔고 — DCA는 별도 커맨드(DcaBacktestCommand)라 값으로 받는다
        DayState(BigDecimal seed, int holdings, BigDecimal initialAvgPrice, BigDecimal day0Close) {
            BigDecimal avgPrice = holdings > 0 ? initialAvgPrice : null;
            if (holdings > 0 && avgPrice == null) {
                throw new IllegalArgumentException("보유 수량이 있으면 평단가가 필요합니다.");
            }
            this.balance = new AccountBalance(holdings, avgPrice, seed);
            this.principal = seed.add(stockValue(holdings, day0Close));
            this.cycleStartAmount = principal;
        }

        // 총 현금 = 전략 원장 예수금 + 유휴 현금 — 자산 평가용(매수 예산은 원장 예수금만)
        BigDecimal totalCash() {
            return balance.deposit().add(idleCash);
        }

        // 청산 후 사이클 재시작 — 운영 CycleRotationService와 같은 원장 기준 의미론(증권사 잔고 조회 없음)
        // 시드: CycleRestartPolicy.nextSeed — 손실 뒤엔 남은 돈 전부, 수익 뒤엔 시작 금액 + 수익 × 재투자 비율
        // false면 매매 중단: 자동 시작 꺼짐은 운영처럼 전략 일시중지, 시드가 1주 가격(청산일 종가) 미만이면 운영처럼 새 사이클 없이 일시중지
        boolean restartCycle(CycleRestartPolicy policy, DailyCandle candle, List<String> warnings) {
            LocalDate date = candle.date();
            if (!policy.autoStart()) {
                stopped = true;
                warnings.add(date + ": 사이클이 종료되어 이후 매매를 중단했습니다(사이클 종료 후 재시작 안 함).");
                return false;
            }
            BigDecimal ledger = balance.deposit();
            BigDecimal seed = policy.nextSeed(cycleStartAmount, ledger);
            if (seed.compareTo(candle.close()) < 0) {
                stopped = true;
                warnings.add(date + ": 새 사이클 시작 금액(" + usd(seed) + ")이 1주 가격(" + usd(candle.close())
                        + ")보다 적어 새 사이클을 시작하지 못하고 매매를 중단했습니다.");
                return false;
            }
            // 시드를 넘는 원장 예수금(재투자하지 않은 수익분)은 전략 밖 유휴 현금으로 — 평가금엔 남고 매수 예산엔 쓰이지 않는다
            idleCash = idleCash.add(ledger.subtract(seed));
            balance = balance.withDeposit(seed);
            cycleStartAmount = seed;
            startNextCycle(date);
            return true;
        }

        // 새 사이클 시작 기록 — 카운터와 시작일을 함께 갱신한다
        void startNextCycle(LocalDate startDate) {
            cycleCount++;
            cycleStartDates.add(startDate);
        }

        // 체결 반영 — 잔고·체결건수 갱신
        void applyFills(List<Execution> executions) {
            if (executions.isEmpty()) return;
            // broker 체결 → 잔고 재계산용 Fill (matching이 broker를 참조하지 않도록 호출부에서 변환)
            List<AccountBalance.Fill> fills = executions.stream()
                    .map(e -> (AccountBalance.Fill) new AccountBalance.Fill() {
                        @Override public OrderDirection direction() { return e.direction(); }
                        @Override public BigDecimal quantity() { return BigDecimal.valueOf(e.quantity()); }
                        @Override public BigDecimal amount() { return e.amount(); }
                    })
                    .toList();
            balance = balance.applyExecutions(fills);
            tradeCount += executions.size();
        }
    }

    // VR 루프의 가변 상태 — 롤오버가 여러 값을 한꺼번에 갱신해야 해 record 대신 가변 홀더로 둔다
    private static final class VrState extends DayState {
        BigDecimal value;                      // 현재 V값
        long rampWeeks;                        // rolloverBaseDate 시점의 일정상 램프 경과 주수(최초 0, 주기마다 +주기)
        LocalDate rolloverBaseDate;            // 다음 due일을 세는 기준 — 현재 사이클 시작일, 보류로 주기를 넘겼으면 마지막으로 지난 롤오버일
        BigDecimal poolLimit;                  // 이번 사이클 매수 상한
        BigDecimal poolUsed = BigDecimal.ZERO; // 이번 사이클 매수 체결 누계
        String holdReason;                     // 진행 중인 롤오버 보류 사유 문구(날짜 제외) — 같은 사유 경고 중복 방지
        DailyCandle dueEvaluationCandle;       // 현재 사이클 due일 이하 마지막 캔들 — 롤오버 평가 기준(휴장 due일 보정)

        VrState(BacktestCommand command, StrategyVrDetail detail, DailyCandle firstCandle) {
            super(command, firstCandle.close());
            this.value = initialVrValue(command, firstCandle.close());
            this.rolloverBaseDate = firstCandle.date();
            this.poolLimit = StrategyVrDetail.poolLimitOf(command.seedOrZero(), detail.poolLimitRateAt(0));
        }

        // 공통 체결 반영에 이번 사이클 매수 사용액 누계를 덧붙인다
        @Override
        void applyFills(List<Execution> executions) {
            if (executions.isEmpty()) return;
            super.applyFills(executions);
            poolUsed = poolUsed.add(executions.stream()
                    .filter(e -> e.direction() == OrderDirection.BUY)
                    .map(Execution::amount)
                    .reduce(BigDecimal.ZERO, BigDecimal::add));
        }

        // 롤오버 보류 경고 — 매 거래일 재판정되므로 같은 사유는 보류 구간당 1회만, 사유가 바뀌면 새로 남긴다
        void warnHold(List<String> warnings, String message) {
            String reason = message.substring(message.indexOf(':'));
            if (reason.equals(holdReason)) return;
            warnings.add(message);
            holdReason = reason;
        }

        // 적립·인출을 실제 예수금에 반영 — 운영 VrCycleRolloverService의 adjustedPool과 동일(음수 여부는 호출 전 보류 판정으로 걸러진다)
        void applyRecurringCashFlow(int recurringAmount) {
            if (recurringAmount == 0) return;
            BigDecimal amount = BigDecimal.valueOf(recurringAmount);
            principal = principal.add(amount);
            balance = balance.withDeposit(balance.deposit().add(amount));
        }
    }

    // INFINITE 루프의 가변 상태 — 리버스모드 상태 머신 + 사이클 스코프 별지점 윈도우
    private static final class InfiniteState extends DayState {
        final int divisionCount;                                  // 분할 수 — 사이클 전체에서 고정(재등록 시 변경은 범위 밖)
        boolean reverseMode;                                      // 현재 리버스모드 여부
        boolean isFirstReverseDay;                                // 오늘이 리버스모드 진입 첫날인지
        int prevDayHoldings;                                      // 어제 이터레이션 종료 시점 보유수량 — 청산(사이클 종료) 판정용
        final Deque<BigDecimal> recentCloses = new ArrayDeque<>(); // 현재 사이클 최근 종가(최대 5개) — 별지점 산출용

        InfiniteState(BacktestCommand command, BigDecimal day0Close) {
            super(command, day0Close);
            this.divisionCount = command.divisionCount() != null
                    ? command.divisionCount() : StrategyDefaults.DEFAULT_DIVISION_COUNT;
            // 시작 보유분이 있으면 청산 판정 기준선도 그만큼에서 출발 — 0으로 두면 매매 없는 첫날에도 오탐은 없지만(§엔진 주석 참고) 명시적으로 맞춰둔다
            this.prevDayHoldings = this.balance.wholeShares();
        }

        // 오늘 종가를 별지점 윈도우에 append — 6개째부터 가장 오래된 값을 버린다
        void pushClose(BigDecimal close) {
            recentCloses.addLast(close);
            if (recentCloses.size() > STAR_POINT_WINDOW) recentCloses.removeFirst();
        }

        // 리버스모드 상태 전이 — 전이 공식은 InfinitePosition.nextReverseMode에 그대로 위임
        void applyReverseModeTransition(StrategyTicker ticker, BigDecimal closingPrice) {
            boolean prevReverseMode = reverseMode;
            InfinitePosition probe = new InfinitePosition(balance, ticker, closingPrice, divisionCount);
            boolean nextReverseMode = probe.nextReverseMode(prevReverseMode);
            isFirstReverseDay = !prevReverseMode && nextReverseMode;
            reverseMode = nextReverseMode;
        }

        // 별지점 = 현재 사이클 최근 종가 평균(scale=2, HALF_UP) — 리버스모드 2일차부터만 사용(첫날은 MOC 즉시 청산)
        BigDecimal starPointPrice() {
            if (!reverseMode || isFirstReverseDay || recentCloses.isEmpty()) return null;
            BigDecimal sum = recentCloses.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
            return sum.divide(BigDecimal.valueOf(recentCloses.size()), Currency.USD.amountScale(), HALF_UP);
        }

        // 새 사이클 시작 — 리버스모드·별지점 윈도우 리셋 (자산 처리는 restartCycle의 재시작 정책 몫)
        void resetReverseMode() {
            reverseMode = false;
            isFirstReverseDay = false;
            recentCloses.clear();
        }
    }

    // PRIVACY 루프의 가변 상태 — 결측 구간 요약용 커서 (배수 산출 기준 자산은 공통 cycleStartAmount)
    private static final class PrivacyState extends DayState {
        int prevDayHoldings;          // 어제 이터레이션 종료 시점 보유수량 — 청산(사이클 종료) 판정용
        LocalDate missingBaseFrom;    // 진행 중인 기준 매매표 결측 구간 시작일 (없으면 null)
        LocalDate missingBaseTo;      // 진행 중인 결측 구간 마지막 날
        int missingBaseDays;          // 진행 중인 결측 구간 일수

        PrivacyState(BacktestCommand command, BigDecimal day0Close) {
            super(command, day0Close);
            this.prevDayHoldings = balance.wholeShares();
        }

        // 오늘을 진행 중인 결측 구간에 편입 — 경고는 구간이 닫힐 때 1건만 기록한다
        void recordMissingBase(LocalDate date) {
            if (missingBaseFrom == null) missingBaseFrom = date;
            missingBaseTo = date;
            missingBaseDays++;
        }

        // 결측 구간 종료 — 누적된 구간을 한 줄로 요약해 남기고 커서를 비운다
        void flushMissingBaseGap(List<String> warnings) {
            if (missingBaseFrom == null) return;
            warnings.add(missingBaseFrom + " ~ " + missingBaseTo + "(총 " + missingBaseDays + "일): 기준 매매표가 없어 매매하지 않았습니다.");
            missingBaseFrom = null;
            missingBaseTo = null;
            missingBaseDays = 0;
        }
    }

    // DCA 루프의 가변 상태 — 영구 사이클(롤오버·재시작 없음), 입금·회차·체결 집계만 얹는다
    private static final class DcaState extends DayState {
        BigDecimal totalDeposited = BigDecimal.ZERO; // 회차마다 입금한 누계
        BigDecimal buyAmount = BigDecimal.ZERO;      // 매수 체결 금액 누계
        int buyQuantity;                             // 매수 체결 수량 누계
        int orderedCount;                            // 낸 주문 수(규칙 × 실행일)
        int filledCount;                             // 체결된 주문 수
        final Map<DcaSkipReason, Integer> skipCounts = new EnumMap<>(DcaSkipReason.class); // 건너뜀 사유별 건수
        final Map<String, RuleTally> ruleTallies = new HashMap<>(); // ruleKey → 규칙별 주문·체결·건너뜀 건수
        LocalDate dataGapFrom;   // 데이터 결측으로 건너뛴 첫 회차 세션
        LocalDate dataGapTo;     // 데이터 결측으로 건너뛴 마지막 회차 세션
        int dataGapRounds;       // 데이터 결측으로 건너뛴 판정 건수(규칙 × 실행일)

        DcaState(DcaBacktestCommand command, BigDecimal day0Close) {
            super(command.seedOrZero(), command.holdingsOrZero(), command.initialAvgPrice(), day0Close);
        }

        // 회차 입금 — 원장 예수금과 원금에 같이 더한다(TWR은 원금 증감을 흐름으로 뺀다)
        void deposit(BigDecimal amount) {
            if (amount.signum() <= 0) return;
            balance = balance.withDeposit(balance.deposit().add(amount));
            principal = principal.add(amount);
            totalDeposited = totalDeposited.add(amount);
        }

        // 회차 판정 결과 집계 — 데이터 결측은 날짜 범위까지 기록해 경고 1건으로 요약한다
        void recordRound(LocalDate session, List<PlannedOrder> orders, List<DcaRuleDecision.Skipped> skips) {
            for (PlannedOrder order : orders) {
                orderedCount++;
                tally(DcaRule.ruleKeyOf(order.orderLeg())).ordered++;
            }
            for (DcaRuleDecision.Skipped skip : skips) {
                skipCounts.merge(skip.reason(), 1, Integer::sum);
                tally(skip.ruleKey()).skipped++;
                if (skip.reason() == DcaSkipReason.DATA_UNAVAILABLE) {
                    if (dataGapFrom == null) dataGapFrom = session;
                    dataGapTo = session;
                    dataGapRounds++;
                }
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

        // 체결 반영 + 체결 집계 — 체결의 주문번호 자리엔 백테스트가 orderLeg("DCA_" + ruleKey)를 싣는다
        @Override
        void applyFills(List<Execution> executions) {
            super.applyFills(executions);
            for (Execution e : executions) {
                filledCount++;
                tally(DcaRule.ruleKeyOf(e.externalOrderId())).filled++;
                if (e.direction() == BUY) {
                    buyAmount = buyAmount.add(e.amount());
                    buyQuantity += e.quantity();
                }
            }
        }

        // 데이터 결측 회차 요약 경고 — 지표 워밍업 부족·상장 전·공포탐욕지수 결측이 원인
        void flushDataGap(List<String> warnings) {
            if (dataGapFrom == null) return;
            warnings.add(dataGapFrom + " ~ " + dataGapTo + " 사이 " + dataGapRounds
                    + "건은 종가·지표·공포탐욕지수 데이터가 없어 주문하지 않았습니다.");
        }

        // 최종 집계 — 원금 대비 수익률은 마지막 포인트(총자산·원금) 기준
        DcaBacktestStats stats(DcaBacktestCommand command, BacktestPoint last) {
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
                    buyAmount.setScale(Currency.USD.amountScale(), HALF_UP), buyQuantity, averageBuyPrice,
                    orderedCount + skipped, orderedCount, filledCount, orderedCount - filledCount, skips, ruleStats);
        }
    }
}
