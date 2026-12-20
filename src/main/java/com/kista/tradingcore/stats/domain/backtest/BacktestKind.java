package com.kista.tradingcore.stats.domain.backtest;

import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.broker.domain.model.Execution;
import com.kista.tradingcore.matching.domain.model.AccountBalance;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.PlanCommon;
import com.kista.tradingcore.matching.domain.strategy.PlanInput;
import com.kista.tradingcore.stats.domain.model.DailyCandle;
import com.kista.tradingcore.trading.domain.model.CycleRestartPolicy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static java.math.RoundingMode.HALF_UP;

// 백테스트 종류별 시뮬레이션 — 공통 루프 상태(잔고·원금·집계)를 갖고, 종류마다 두 가지만 다르다:
// (1) 사이클 판정(롤오버·리버스모드·재시작·회차 입금) 뒤 시뮬레이션 상태로 운영과 같은 PlanInput 만들기 (2) 체결을 상태에 반영하기
// 일봉 루프·예산 검증·가격 캡은 BacktestEngine.runDays 한 곳에 있다. 실행 1회마다 새로 만든다(가변 상태)
abstract sealed class BacktestKind permits VrBacktestKind, InfiniteBacktestKind, PrivacyBacktestKind, DcaBacktestKind {

    final StrategyTicker ticker; // 시뮬레이션 종목
    AccountBalance balance;   // 현재 잔고
    BigDecimal principal;     // 원금 (시드 + 시작 보유분 평가금 + 실제 반영된 적립/인출 누계)
    BigDecimal idleCash = BigDecimal.ZERO; // 전략 밖 유휴 현금 — 재시작 때 재투자하지 않은 수익분(평가금엔 포함)
    BigDecimal cycleStartAmount; // 현재 사이클 시작 금액 — 운영 StrategyCycle.startAmount(개장 예수금 + 개장 보유분 시장가)
    boolean stopped;          // 재시작 정책(자동 시작 꺼짐·새 시드 1주 미만)으로 매매를 멈췄는지
    int tradeCount;           // 체결 건수 누계
    int cycleCount = 1;       // 진행된 사이클 수
    int prevDayHoldings;      // 어제 이터레이션 종료 시점 보유수량 — 청산으로 사이클이 끝나는 종류(INFINITE·PRIVACY)의 청산 판정용
    final List<LocalDate> cycleStartDates = new ArrayList<>(); // 두 번째 사이클부터 각 사이클 시작일

    // 중간부터 시작 — initialHoldings>0이면 avgPrice를 평단가로 두고 시작 보유분을 잔고에 반영한다
    // 원금·사이클 시작 금액의 보유분은 첫 캔들 종가 평가금 — 수익률 기준(첫 포인트 총자산)과 같은 기준이다
    // (운영 startAmount는 등록 시점 시장가지만 백테스트엔 그 조회가 없어 첫 캔들 종가로 근사)
    BacktestKind(BacktestCommand command, BigDecimal day0Close) {
        this(command.ticker(), command.seedOrZero(), command.initialHoldings() != null ? command.initialHoldings() : 0,
                command.initialAvgPrice(), day0Close);
    }

    // 커맨드 종류와 무관한 공통 시작 잔고 — DCA는 별도 커맨드(DcaBacktestCommand)라 값으로 받는다
    BacktestKind(StrategyTicker ticker, BigDecimal seed, int holdings, BigDecimal initialAvgPrice, BigDecimal day0Close) {
        this.ticker = ticker;
        BigDecimal avgPrice = holdings > 0 ? initialAvgPrice : null;
        if (holdings > 0 && avgPrice == null) {
            throw new IllegalArgumentException("보유 수량이 있으면 평단가가 필요합니다.");
        }
        this.balance = new AccountBalance(holdings, avgPrice, seed);
        this.principal = seed.add(stockValue(holdings, day0Close));
        this.cycleStartAmount = principal;
        this.prevDayHoldings = balance.wholeShares(); // 시작 보유분이 있으면 청산 판정 기준선도 그만큼에서 출발
    }

    abstract StrategyType type();

    // 체결·자산 기록이 끝난 오늘(candle) 사이클 판정 후 다음 세션 주문 입력 — empty면 오늘 주문 없음
    // nextSession: 오늘 만든 주문이 체결될 다음 세션 날짜 (마지막 캔들이면 null)
    abstract Optional<PlanInput> prepareDay(DailyCandle candle, LocalDate nextSession, List<String> warnings);

    // 커널에 넘길 계획 기준일(PlanCommon.tradeDate) — 기본은 오늘 캔들 날짜. DCA는 실행일 판정과 같은 다음 세션 날짜를 쓴다
    LocalDate planDate(DailyCandle candle, LocalDate nextSession) {
        return candle.date();
    }

    // 주문 계획 — 운영과 같은 커널 호출. 종류별로 계산 불가 예외를 경고로 바꾸거나 계획 결과를 집계할 때만 재정의한다
    Optional<CycleOrderStrategy.OrderPlan> plan(CycleOrderStrategy<?> strategy, PlanCommon common, PlanInput input,
                                                LocalDate nextSession, List<String> warnings) {
        return strategy.planChecked(common, input);
    }

    // 시작일 직전 세션 캔들 — 있으면 그 캔들로 계획한 주문을 첫 캔들에 체결 판정한다(DCA 첫 세션 회차). 그 외 종류는 없음
    Optional<DailyCandle> planOnlyCandle() {
        return Optional.empty();
    }

    // 루프 종료 뒤 종류별 마무리 경고(진행 중 구간 flush 등)
    void finish(List<String> warnings) {
    }

    // 총 현금 = 전략 원장 예수금 + 유휴 현금 — 자산 평가용(매수 예산은 원장 예수금만)
    BigDecimal totalCash() {
        return balance.deposit().add(idleCash);
    }

    // 청산(어제 보유>0 → 오늘 0)이면 재시작 정책을 적용한다 — 주문 생성 전에 불러야 오늘 주문이 새 사이클 0회차가 된다
    // true면 오늘 주문을 낸다(청산 아님 또는 새 사이클 시작), false면 매매 중단. 이어가는 날은 오늘 종료 보유수량을 기록한다
    // (주문 생성은 보유수량을 바꾸지 않으므로 여기서 "오늘 종료 시점 보유수량"을 확정해도 안전하다)
    boolean continueAfterLiquidation(CycleRestartPolicy policy, DailyCandle candle, List<String> warnings) {
        boolean liquidated = balance.wholeShares() == 0 && prevDayHoldings > 0;
        if (liquidated && !restartCycle(policy, candle, warnings)) return false;
        prevDayHoldings = balance.wholeShares();
        return true;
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
        onCycleRestarted();
        return true;
    }

    // 청산 재시작 뒤 종류별 사이클 스코프 상태 초기화(INFINITE 리버스모드 등) — 기본은 없음
    void onCycleRestarted() {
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

    // 보유분 평가금 = 종가 × 보유수량 (보유 없으면 0) — 금액 자릿수로 반올림
    static BigDecimal stockValue(int holdings, BigDecimal close) {
        return holdings > 0
                ? close.multiply(BigDecimal.valueOf(holdings)).setScale(Currency.USD.amountScale(), HALF_UP)
                : BigDecimal.ZERO;
    }

    // 보유분 시장가 평가액 = 종가 × 보유수량
    static BigDecimal marketValue(DailyCandle candle, int holdings) {
        return candle.close().multiply(BigDecimal.valueOf(holdings));
    }

    // 경고 문구용 달러 금액 표기 — 천 단위 구분 + 소수 2자리
    static String usd(BigDecimal amount) {
        return Currency.USD.display(amount);
    }
}
