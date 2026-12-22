package com.kista.tradingcore.stats.domain.backtest;

import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.StrategyDefaults;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.matching.domain.model.InfinitePosition;
import com.kista.tradingcore.matching.domain.strategy.InfiniteInput;
import com.kista.tradingcore.matching.domain.strategy.PlanInput;
import com.kista.tradingcore.stats.domain.model.DailyCandle;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Optional;

import static java.math.RoundingMode.HALF_UP;

// INFINITE 시뮬레이션 — 리버스모드 상태 머신 + 사이클 스코프 별지점 윈도우
final class InfiniteBacktestKind extends BacktestKind {

    // 리버스모드 별지점 산출에 쓰는 최근 종가 개수 — 운영 InfiniteKind.STAR_POINT_WINDOW와 동일
    private static final int STAR_POINT_WINDOW = 5;

    private final BacktestCommand command;                    // 재시작 정책 등 실행 입력
    final int divisionCount;                                  // 분할 수 — 사이클 전체에서 고정(재등록 시 변경은 범위 밖)
    boolean reverseMode;                                      // 현재 리버스모드 여부
    boolean isFirstReverseDay;                                // 오늘이 리버스모드 진입 첫날인지
    int prevDayHoldings;                                      // 어제 이터레이션 종료 시점 보유수량 — 청산(사이클 종료) 판정용
    final Deque<BigDecimal> recentCloses = new ArrayDeque<>(); // 현재 사이클 최근 종가(최대 5개) — 별지점 산출용

    InfiniteBacktestKind(BacktestCommand command, BigDecimal day0Close) {
        super(command, day0Close);
        this.command = command;
        this.divisionCount = command.divisionCount() != null
                ? command.divisionCount() : StrategyDefaults.DEFAULT_DIVISION_COUNT;
        // 시작 보유분이 있으면 청산 판정 기준선도 그만큼에서 출발 — 0으로 두면 매매 없는 첫날에도 오탐은 없지만 명시적으로 맞춰둔다
        this.prevDayHoldings = this.balance.wholeShares();
    }

    @Override
    StrategyType type() {
        return StrategyType.INFINITE;
    }

    // 하루 처리 — 순서 고정: 별지점 윈도우 갱신 → 리버스모드 전이 → 사이클 종료 판정 → 주문 입력
    @Override
    Optional<PlanInput> prepareDay(DailyCandle candle, LocalDate nextSession, List<String> warnings) {
        if (stopped) return Optional.empty(); // 사이클 재시작 정책(자동 시작 꺼짐)으로 매매 중단된 뒤엔 주문 없음
        // 오늘 종가는 리버스모드 여부와 무관하게 매일 윈도우에 쌓는다(사이클 스코프 — 종료 시 함께 비워짐)
        pushClose(candle.close());

        // 리버스모드 전이 — 오늘 체결까지 반영한 잔고와 오늘 종가로 판정(운영 CyclePositionPersistor.computeNewReverseMode와 동일 타이밍)
        applyReverseModeTransition(ticker, candle.close());

        // 청산(어제 보유>0 → 오늘 0) 판정은 반드시 주문 생성 전 — 오늘 주문은 새 사이클의 0회차 주문이어야 한다
        if (balance.wholeShares() == 0 && prevDayHoldings > 0) {
            if (!restartCycle(command.cycleRestart(), candle, warnings)) return Optional.empty();
            resetReverseMode();
        }
        // 주문 생성은 보유수량을 바꾸지 않으므로 여기서 "오늘 종료 시점 보유수량"을 확정해도 안전하다(모든 분기 공통 통과 지점)
        prevDayHoldings = balance.wholeShares();

        // 다음 세션 기준 전일종가 = 오늘 종가 — 0회차 평단 대용가·캡 기준가 공용
        return Optional.of(new InfiniteInput(divisionCount, candle.close(), starPointPrice(), reverseMode, isFirstReverseDay));
    }

    // 오늘 종가를 별지점 윈도우에 append — 6개째부터 가장 오래된 값을 버린다
    private void pushClose(BigDecimal close) {
        recentCloses.addLast(close);
        if (recentCloses.size() > STAR_POINT_WINDOW) recentCloses.removeFirst();
    }

    // 리버스모드 상태 전이 — 전이 공식은 InfinitePosition.nextReverseMode에 그대로 위임
    private void applyReverseModeTransition(StrategyTicker ticker, BigDecimal closingPrice) {
        boolean prevReverseMode = reverseMode;
        InfinitePosition probe = new InfinitePosition(balance, ticker, closingPrice, divisionCount);
        boolean nextReverseMode = probe.nextReverseMode(prevReverseMode);
        isFirstReverseDay = !prevReverseMode && nextReverseMode;
        reverseMode = nextReverseMode;
    }

    // 별지점 = 현재 사이클 최근 종가 평균(scale=2, HALF_UP) — 리버스모드 2일차부터만 사용(첫날은 MOC 즉시 청산)
    private BigDecimal starPointPrice() {
        if (!reverseMode || isFirstReverseDay || recentCloses.isEmpty()) return null;
        BigDecimal sum = recentCloses.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
        return sum.divide(BigDecimal.valueOf(recentCloses.size()), Currency.USD.amountScale(), HALF_UP);
    }

    // 새 사이클 시작 — 리버스모드·별지점 윈도우 리셋 (자산 처리는 restartCycle의 재시작 정책 몫)
    private void resetReverseMode() {
        reverseMode = false;
        isFirstReverseDay = false;
        recentCloses.clear();
    }
}
