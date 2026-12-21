package com.kista.tradingcore.stats.domain.backtest;

import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.model.PlanState;
import com.kista.tradingcore.matching.domain.model.PlannedOrder;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategies;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.PlanCommon;
import com.kista.tradingcore.matching.domain.strategy.PlanInput;
import com.kista.tradingcore.matching.domain.strategy.PriceCapPolicy;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBase;
import com.kista.tradingcore.stats.domain.model.DailyCandle;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.kista.shared.kernel.OrderDirection.BUY;

// 백테스트 시뮬레이션 엔진 — 일봉을 하루씩 진행하며 기존 전략 순수 함수를 올바른 순서로 호출한다
// 새 매매 수식은 하나도 만들지 않는다: 주문 생성·V값 갱신·가격 캡·램프는 전부 matching/domain/strategy·matching/domain/model에 위임
// 종류별 차이(사이클 판정·입력 조립·체결 부가 상태·마무리 경고)는 BacktestKind 4구현 몫이다
// domain 레이어는 Spring 빈 금지(HexagonalArchitectureTest) — 평범한 생성자 주입
public class BacktestEngine {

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
            case VR -> runDays(candles, new VrBacktestKind(command, candles.getFirst()));
            case INFINITE -> runDays(candles, new InfiniteBacktestKind(command, candles.getFirst().close()));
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
        return runDays(candles, new PrivacyBacktestKind(command, candles.getFirst().close(), privacyBases));
    }

    // DCA 전용 진입점 — 규칙 목록·현금 흐름 방식·지표/공포탐욕 입력이 있어 run()과 분리했다
    // candles는 command.from()~to() 분할 수정 일봉(체결·평가용), 지표는 inputs의 배당 수정 일봉을 비율 보정해 쓴다
    public Output runDca(List<DailyCandle> candles, DcaBacktestCommand command, DcaMarketInputs inputs) {
        if (candles.isEmpty()) return new Output(List.of(), 0, 0, List.of(), List.of());
        DcaBacktestKind kind = new DcaBacktestKind(command, inputs, candles.getFirst().close());
        Output output = runDays(candles, kind);
        BacktestPoint last = output.points().getLast();
        return new Output(output.points(), output.tradeCount(), output.cycleCount(), output.cycleStartDates(),
                output.warnings(), kind.stats(last));
    }

    // --- 전략 공통 일봉 루프 ---

    // 전략 무관 일봉 루프 — look-ahead 불변조건(어제 주문만 오늘 체결)을 여기 한 곳에서만 관리한다
    // 캔들 D 처리 끝에 만드는 주문은 세션 D+1에 체결된다 — 운영이 세션 S 주문을 S-1 확정 종가로 만드는 것과 같게
    // 주문 기준가(전일종가·캡 기준가)는 오늘(D) 종가를 쓴다(D 종가는 D+1 주문 시점에 이미 확정된 값이라 look-ahead가 아니다)
    private Output runDays(List<DailyCandle> candles, BacktestKind kind) {
        List<String> warnings = new ArrayList<>();
        List<BacktestPoint> points = new ArrayList<>();
        // 어제 생성한 주문 — 오늘 캔들로 체결 판정. 시작일 직전 세션 캔들이 있으면(DCA 첫 세션 회차) 그 계획으로 시작한다
        List<PlannedOrder> pending = kind.planOnlyCandle()
                .map(c -> planDay(kind, c, candles.getFirst().date(), warnings))
                .orElse(List.of());
        // 매수 예산 거절 연속구간 커서 — VR 보류·PRIVACY 결측요약과 동일 취지로 일별 경고 폭주를 막는다
        LocalDate rejectFrom = null;
        LocalDate rejectTo = null;
        int rejectDays = 0;

        for (int i = 0; i < candles.size(); i++) {
            DailyCandle candle = candles.get(i);
            LocalDate nextSession = i + 1 < candles.size() ? candles.get(i + 1).date() : null;

            // (1) 어제 주문을 오늘 캔들로 체결 — 오늘 만든 주문은 오늘 체결하지 않는다(look-ahead 방지 핵심 불변조건)
            // BUY는 원장 예산 검증을 통과한 지정가 이하로만 체결되므로 전략 예수금은 음수가 될 수 없다
            kind.applyFills(FillSimulator.simulate(pending, candle));

            // (2) 오늘 EOD 자산 기록 — 보유분은 평단가가 아닌 종가 시장가로 평가, 현금은 전략 밖 유휴 현금까지 포함
            points.add(new BacktestPoint(candle.date(),
                    kind.totalCash().add(BacktestKind.marketValue(candle, kind.balance.wholeShares())),
                    kind.principal));

            // (3) 종류별 하루 처리 — 사이클 판정 후 오늘 주문 생성 + 접수 전 BUY 가격 캡 보정
            List<PlannedOrder> planned = planDay(kind, candle, nextSession, warnings);

            // (4) 접수 전 BUY 원장 예산 검증 — 운영 StrategyLedgerBudget.fit과 동일: BUY 지정가 합계(보정 주문 포함)가
            // 전략 원장 예수금을 넘으면 전략 축소안(fitBuysToBudget)을 1회 시도하고, 그래도 넘으면 BUY를 전부 거절한다
            // 유휴 현금(재투자하지 않은 수익분)은 운영처럼 예산에 넣지 않는다(마지막 캔들 주문은 체결 기회가 없어 판정 생략)
            boolean rejected = false;
            BigDecimal budget = kind.balance.deposit();
            if (nextSession != null && AccountBalance.buyTotal(planned).compareTo(budget) > 0) {
                List<PlannedOrder> fitted = strategies.of(kind.type()).fitBuysToBudget(buys(planned), budget);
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
        // 종류별 마무리 경고(PRIVACY 결측 구간·DCA 데이터 결측 flush) — 거절 구간 flush 뒤 순서를 유지한다
        kind.finish(warnings);
        // 마지막 pending은 체결 기회가 없어 자연히 버려진다
        return new Output(List.copyOf(points), kind.tradeCount, kind.cycleCount, List.copyOf(kind.cycleStartDates), List.copyOf(warnings));
    }

    // 하루 주문 생성 — 종류가 만든 입력으로 운영과 같은 전략 커널을 호출하고 접수 전 BUY 가격 캡을 적용한다
    // 캡 재산정에는 plan()이 이미 조립해 상태로 실어 보낸 포지션을 그대로 재사용한다(운영 BuyOrderPriceCapper와 동일 계약)
    private List<PlannedOrder> planDay(BacktestKind kind, DailyCandle candle, LocalDate nextSession, List<String> warnings) {
        Optional<PlanInput> input = kind.prepareDay(candle, nextSession, warnings);
        if (input.isEmpty()) return List.of();
        PlanCommon common = new PlanCommon(kind.balance, kind.ticker, kind.planDate(candle, nextSession), null);
        Optional<CycleOrderStrategy.OrderPlan> plan =
                kind.plan(strategies.of(kind.type()), common, input.get(), nextSession, warnings);
        List<PlannedOrder> orders = plan.map(CycleOrderStrategy.OrderPlan::orders).orElse(List.of());
        // 계획 시점 지정가를 고정하는 종류(DCA)는 재캡하지 않는다 — 운영 TradingCandidatePlanner와 같은 capability 판정
        if (kind.type().capability().fixesPricesAtPlan()) return orders;
        // 다음 세션 기준 전일종가 = 오늘 종가 — 캡 기준가
        return applyBuyCap(kind, orders, candle.close(), plan, candle.date());
    }

    // 매수 예산 거절 연속구간 1건 요약(체결 세션 날짜 기준) — PRIVACY 결측 요약과 동일 포맷 관용구
    private static String buyRejectGapWarning(LocalDate from, LocalDate to, int days) {
        return from + " ~ " + to + "(총 " + days + "일): 매수 주문 합계가 예수금을 넘어 그날 매수 주문을 모두 거절했습니다.";
    }

    // 주문 목록 중 BUY만 — 예산 축소·가격 캡 입력
    private static List<PlannedOrder> buys(List<PlannedOrder> orders) {
        return orders.stream().filter(o -> o.direction() == BUY).toList();
    }

    // 접수 전 BUY 가격 캡 보정 — 운영 BuyOrderPriceCapper.prepareForAllocation과 같은 진입점(전략별 capBuyOrders 위임)
    // 현재가 대용으로 전일 종가를 쓴다(백테스트엔 장중 재조회 현재가가 없다 — 알려진 근사). VR bootstrap·position 없음 판정은 전략 몫
    private List<PlannedOrder> applyBuyCap(BacktestKind kind, List<PlannedOrder> orders, BigDecimal refClose,
                                           Optional<CycleOrderStrategy.OrderPlan> plan, LocalDate tradeDate) {
        BigDecimal cap = PriceCapPolicy.capFor(refClose);
        List<PlannedOrder> buyOrders = buys(orders);
        if (buyOrders.stream().noneMatch(o -> o.price().compareTo(cap) > 0)) return orders;
        List<PlannedOrder> capped = strategies.of(kind.type()).capBuyOrders(buyOrders, cap,
                plan.map(CycleOrderStrategy.OrderPlan::state).orElse(PlanState.NONE), kind.ticker, tradeDate);
        return PriceCapPolicy.replaceBuysPreservingOrder(orders, capped);
    }

    // --- 시작 금액 (BacktestService도 같은 값을 쓴다) ---

    // 초기 V값 — 운영 VrRegistration.resolve()와 동일 우선순위: 직접 입력(>0)이 있으면 그 값,
    // 없으면 보유분 평가금(시작 시점 시장가 × 보유수량). 등록 시점 전일종가 대신 첫 캔들 종가로 근사한다(PRIVACY와 동일 근사)
    // 보유분이 없으면 0 — VrStrategy bootstrap 경로로 첫 포지션을 만든다
    public static BigDecimal initialVrValue(BacktestCommand command, BigDecimal day0Close) {
        BigDecimal explicit = command.vrInitialValue();
        return explicit != null && explicit.signum() > 0 ? explicit : initialStockValue(command, day0Close);
    }

    // 시작 보유분 시장가 평가금 = 첫 캔들 종가 × 보유수량 (보유 없으면 0)
    public static BigDecimal initialStockValue(BacktestCommand command, BigDecimal day0Close) {
        return BacktestKind.stockValue(command.initialHoldings() != null ? command.initialHoldings() : 0, day0Close);
    }
}
