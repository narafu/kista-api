package com.kista.tradingcore.stats.domain.backtest;

import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.matching.domain.strategy.CycleOrderStrategy;
import com.kista.tradingcore.matching.domain.strategy.PlanCommon;
import com.kista.tradingcore.matching.domain.strategy.PlanInput;
import com.kista.tradingcore.matching.domain.strategy.PrivacyInput;
import com.kista.tradingcore.matching.domain.strategy.PrivacyValuationException;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBase;
import com.kista.tradingcore.stats.domain.model.DailyCandle;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;

// PRIVACY 시뮬레이션 — 기준 매매표(날짜별 맵, 호출측이 조달)와 결측 구간 요약 커서
// 배수 산출 기준 자산은 공통 cycleStartAmount
final class PrivacyBacktestKind extends BacktestKind {

    // 기준표가 적용되는 세션 날짜 → 기준표. 키가 없는 날짜는 "기준 매매표 미수신"과 동일 취급 (그날 주문 없음)
    private final Map<LocalDate, PrivacyTradeBase> privacyBases;
    private final BacktestCommand command; // 재시작 정책 등 실행 입력
    int prevDayHoldings;          // 어제 이터레이션 종료 시점 보유수량 — 청산(사이클 종료) 판정용
    LocalDate missingBaseFrom;    // 진행 중인 기준 매매표 결측 구간 시작일 (없으면 null)
    LocalDate missingBaseTo;      // 진행 중인 결측 구간 마지막 날
    int missingBaseDays;          // 진행 중인 결측 구간 일수

    PrivacyBacktestKind(BacktestCommand command, BigDecimal day0Close, Map<LocalDate, PrivacyTradeBase> privacyBases) {
        super(command, day0Close);
        this.privacyBases = privacyBases;
        this.command = command;
        this.prevDayHoldings = balance.wholeShares();
    }

    @Override
    StrategyType type() {
        return StrategyType.PRIVACY;
    }

    // 사이클 종료 판정(endsCycleOnLiquidation=true, 리버스모드 없음) 후 다음 세션 주문 입력
    // 배수(multiple = 우리 자산 ÷ FIDA 자산, 전일종가 기준)는 PrivacyStrategy가 내부에서 산출한다 — 여기서 재계산하지 않는다
    // privacyBases 키는 기준표가 적용되는 세션 날짜다 — 오늘 만든 주문은 다음 세션에 체결되므로 다음 세션의 기준표를 쓴다
    // (첫 캔들 세션은 그 전날 계획 단계가 없어 매매 없음 — 운영도 등록 다음 배치부터 주문한다)
    @Override
    Optional<PlanInput> prepareDay(DailyCandle candle, LocalDate nextSession, List<String> warnings) {
        if (stopped) return Optional.empty(); // 사이클 재시작 정책(자동 시작 꺼짐)으로 매매 중단된 뒤엔 주문 없음
        // 청산(어제 보유>0 → 오늘 0) 판정은 반드시 주문 생성 전 — 오늘 주문은 새 사이클 개장 자산(cycleStartAmount) 기준이어야 한다
        if (balance.wholeShares() == 0 && prevDayHoldings > 0
                && !restartCycle(command.cycleRestart(), candle, warnings)) {
            return Optional.empty();
        }
        // 주문 생성은 보유수량을 바꾸지 않으므로 여기서 "오늘 종료 시점 보유수량"을 확정해도 안전하다
        prevDayHoldings = balance.wholeShares();

        if (nextSession == null) return Optional.empty(); // 마지막 캔들 — 체결될 세션이 없다
        PrivacyTradeBase base = privacyBases.get(nextSession); // 없으면 null — plan()이 스스로 Optional.empty()를 낸다

        // 결측은 구간 단위로 1건만 요약 기록(세션 날짜 기준) — 데이터 시작일 이전 구간이 수백 일 이어져도 경고가 폭주하지 않는다
        if (base == null) recordMissingBase(nextSession);
        else flushMissingBaseGap(warnings);

        // 오늘 종가 = 다음 세션 기준 전일종가라 look-ahead 아님 — 배수 평가가격(valuationPrice)으로 쓴다
        BigDecimal refClose = candle.close();
        return Optional.of(new PrivacyInput(refClose, base == null ? null : base.toPlan(), refClose));
    }

    // 자산 무효 세션은 주문 없이 경고만 남기고 다음 세션으로 진행
    @Override
    Optional<CycleOrderStrategy.OrderPlan> plan(CycleOrderStrategy<?> strategy, PlanCommon common, PlanInput input,
                                                LocalDate nextSession, List<String> warnings) {
        try {
            return strategy.planChecked(common, input);
        } catch (PrivacyValuationException e) {
            warnings.add("%s PRIVACY 배수 산출 불가 — 주문 없음: %s".formatted(nextSession, e.getMessage()));
            return Optional.empty();
        }
    }

    // 마지막 캔들까지 이어진 결측 구간은 루프 안에서 닫힐 기회가 없다 — 여기서 flush
    @Override
    void finish(List<String> warnings) {
        flushMissingBaseGap(warnings);
    }

    // 오늘을 진행 중인 결측 구간에 편입 — 경고는 구간이 닫힐 때 1건만 기록한다
    private void recordMissingBase(LocalDate date) {
        if (missingBaseFrom == null) missingBaseFrom = date;
        missingBaseTo = date;
        missingBaseDays++;
    }

    // 결측 구간 종료 — 누적된 구간을 한 줄로 요약해 남기고 커서를 비운다
    private void flushMissingBaseGap(List<String> warnings) {
        if (missingBaseFrom == null) return;
        warnings.add(missingBaseFrom + " ~ " + missingBaseTo + "(총 " + missingBaseDays + "일): 기준 매매표가 없어 매매하지 않았습니다.");
        missingBaseFrom = null;
        missingBaseTo = null;
        missingBaseDays = 0;
    }
}
