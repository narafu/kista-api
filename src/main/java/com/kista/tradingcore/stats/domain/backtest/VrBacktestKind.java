package com.kista.tradingcore.stats.domain.backtest;

import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.matching.domain.model.StrategyVrDetail;
import com.kista.tradingcore.matching.domain.model.VrPosition;
import com.kista.tradingcore.matching.domain.strategy.PlanInput;
import com.kista.tradingcore.matching.domain.strategy.VrInput;
import com.kista.tradingcore.stats.domain.model.DailyCandle;
import com.kista.tradingcore.trading.domain.creation.VrRampParams;
import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

// VR 시뮬레이션 — 롤오버가 여러 값을 한꺼번에 갱신해야 해 가변 상태로 둔다
final class VrBacktestKind extends BacktestKind {

    private final BacktestCommand command;  // 주기·밴드·적립액 등 실행 입력
    private final StrategyVrDetail detail;  // 램프·주기 — 백테스트 입력에서 만든 고정 버전 상세
    BigDecimal value;                      // 현재 V값
    long rampWeeks;                        // rolloverBaseDate 시점의 일정상 램프 경과 주수(최초 0, 롤오버마다 +주기)
    LocalDate rolloverBaseDate;              // 다음 due일을 세는 기준 — 현재 사이클 시작일, 보류로 주기를 넘겼으면 마지막으로 지난 롤오버일
    BigDecimal poolLimit;                  // 이번 사이클 매수 상한
    BigDecimal poolUsed = BigDecimal.ZERO; // 이번 사이클 매수 체결 누계
    String holdReason;                     // 진행 중인 롤오버 보류 사유 문구(날짜 제외) — 같은 사유 경고 중복 방지
    DailyCandle dueEvaluationCandle;       // 현재 사이클 due일 이하 마지막 캔들 — 롤오버 평가 기준(휴장 due일 보정)

    VrBacktestKind(BacktestCommand command, DailyCandle firstCandle) {
        super(command, firstCandle.close());
        this.command = command;
        this.detail = vrDetail(command);
        this.value = BacktestEngine.initialVrValue(command, firstCandle.close());
        this.rolloverBaseDate = firstCandle.date();
        this.poolLimit = StrategyVrDetail.poolLimitOf(command.seed(), detail.poolLimitRateAt(0));
    }

    @Override
    StrategyType type() {
        return StrategyType.VR;
    }

    // 롤오버 판정 — 오늘 체결까지 반영한 잔고 기준으로 판정해야 오늘 새 사이클의 첫 주문이 나온다
    // referencePrice는 다음 세션 기준 전일종가(= 오늘 종가)로 채운다 — 백테스트엔 장중 재조회 현재가가 없다(알려진 근사)
    @Override
    Optional<PlanInput> prepareDay(DailyCandle candle, @Nullable LocalDate nextSession, List<String> warnings) {
        rolloverIfDue(candle, nextSession, warnings);
        return Optional.of(new VrInput(value, command.vrBandWidth(), poolLimit, poolUsed, candle.close()));
    }

    // VR N주 롤오버 — 운영 VrCycleRolloverService와 동일 순서
    // (인출 반영 예수금 음수면 보류 → 조정 전 예수금으로 V′ 계산 → V′≤0이면 보류 → 입출금 반영 후 새 사이클)
    private void rolloverIfDue(DailyCandle candle, @Nullable LocalDate nextSession, List<String> warnings) {
        LocalDate dueDate = rolloverBaseDate.plusWeeks(command.vrIntervalWeeks());
        // 평가 기준 캔들 = due일 이전 마지막 캔들(롤오버일) — 운영 SessionTradeDates.lastOpenOnOrBefore와 동일, 보류 후 재시도도 같은 캔들로 평가한다
        if (!candle.date().isAfter(dueDate)) dueEvaluationCandle = candle;
        if (!rolloverReached(dueDate, candle, nextSession)) return;
        // 보류 중 다음 롤오버일까지 왔으면 그 날짜로 기준을 옮긴다 — 밀린 주기는 한 번에 넘기고 적립·인출은 1회만(운영 VrRolloverSchedule과 동일)
        LocalDate followingDue = dueEvaluationCandle.date().plusWeeks(command.vrIntervalWeeks());
        if (candle.date().isAfter(dueEvaluationCandle.date()) && rolloverReached(followingDue, candle, nextSession)) {
            rolloverBaseDate = dueEvaluationCandle.date();
            rampWeeks += command.vrIntervalWeeks();
            dueEvaluationCandle = candle;
        }

        // 인출 반영 후 예수금이 음수면 V′ 계산 전에 보류 — 운영과 동일(예수금을 0으로 깎아 진행하지 않는다)
        if (balance.deposit().add(BigDecimal.valueOf(command.vrRecurringAmount())).signum() < 0) {
            warnHold(warnings, candle.date(), "인출액이 예수금을 초과해 VR 주기 갱신을 보류했습니다.");
            return;
        }

        // 램프 경과 주수 = 기준일의 일정상 주수 + 주기 — 운영 롤오버와 같이 앞당긴 롤오버일이 아닌 일정으로 세고, 사이클마다 리셋하지 않는다
        long weeks = rampWeeks + command.vrIntervalWeeks();
        DailyCandle evaluationCandle = dueEvaluationCandle;
        BigDecimal evaluation = marketValue(evaluationCandle, balance.wholeShares());
        BigDecimal newValue = VrPosition.nextValue(value, balance.deposit(),
                detail.gradientAt(weeks), command.vrRecurringAmount(), evaluation);

        // V′≤0이면 롤오버 보류 — 사이클을 유지해 다음 거래일에 재판정한다
        if (newValue.signum() <= 0) {
            warnHold(warnings, candle.date(), "다음 주기 목표 평가금(V)이 0 이하로 계산되어 VR 주기 갱신을 보류했습니다.");
            return;
        }

        applyRecurringCashFlow(command.vrRecurringAmount());
        value = newValue;
        // 새 사이클 시작일 = 평가 기준일(항상 실제 거래일) — 실행일을 쓰면 휴장 due일마다 N주 스케줄이 누적해서 밀린다
        rolloverBaseDate = evaluationCandle.date();
        rampWeeks = weeks;
        // 새 사이클의 poolLimit — 자본 조정까지 반영한 개장 예수금 × 램프 재계산 비율
        poolLimit = StrategyVrDetail.poolLimitOf(balance.deposit(), detail.poolLimitRateAt(weeks));
        poolUsed = BigDecimal.ZERO;
        startNextCycle(rolloverBaseDate);
        holdReason = null;
    }

    // 롤오버일 도래 — 오늘이 due일 이후거나, 다음 캔들이 due일을 넘는다(오늘이 due일 이전 마지막 거래일). 운영과 같이 비거래 due일은 직전 거래일에 미리 롤오버
    // 마지막 캔들(nextSession=null)은 다음 거래일을 모르니 due일 전이면 기다린다
    private static boolean rolloverReached(LocalDate dueDate, DailyCandle candle, @Nullable LocalDate nextSession) {
        return !candle.date().isBefore(dueDate) || (nextSession != null && nextSession.isAfter(dueDate));
    }

    // 공통 체결 반영에 이번 사이클 매수 사용액 누계를 덧붙인다
    @Override
    void applyFills(List<SimulatedFill> fills) {
        if (fills.isEmpty()) return;
        super.applyFills(fills);
        poolUsed = poolUsed.add(fills.stream()
                .filter(f -> f.direction() == OrderDirection.BUY)
                .map(SimulatedFill::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    // 롤오버 보류 경고 — 매 거래일 재판정되므로 같은 사유는 보류 구간당 1회만, 사유가 바뀌면 새로 남긴다
    private void warnHold(List<String> warnings, LocalDate date, String reason) {
        if (reason.equals(holdReason)) return;
        warnings.add(date + ": " + reason);
        holdReason = reason;
    }

    // 적립·인출을 실제 예수금에 반영 — 운영 VrCycleRolloverService의 adjustedPool과 동일(음수 여부는 호출 전 보류 판정으로 걸러진다)
    private void applyRecurringCashFlow(int recurringAmount) {
        if (recurringAmount == 0) return;
        BigDecimal amount = BigDecimal.valueOf(recurringAmount);
        principal = principal.add(amount);
        balance = balance.withDeposit(balance.deposit().add(amount));
    }

    // VR 상세 — 램프 8파라미터는 운영 전략 등록과 같은 기본값 표로 정규화된 값(BacktestCommand.vrRamp())을 그대로 쓴다
    private static StrategyVrDetail vrDetail(BacktestCommand command) {
        VrRampParams ramp = command.vrRamp();
        return new StrategyVrDetail(null, command.vrIntervalWeeks(), command.vrBandWidth(),
                command.vrRecurringAmount(), ramp.initialGradient(), ramp.gGraceWeeks(), ramp.gStepWeeks(),
                ramp.gMax(), ramp.initialPoolLimitRate(), ramp.pGraceWeeks(), ramp.pStepWeeks(), ramp.poolLimitFloor());
    }
}
