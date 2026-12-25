package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.domain.model.StrategyCycleVrDetail;
import com.kista.tradingcore.matching.domain.model.StrategyVrDetail;
import com.kista.tradingcore.trading.domain.model.VrSummary;
import com.kista.tradingcore.trading.domain.creation.VrRampParams;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.UUID;

// VR 전략의 버전 상세·사이클 상세 저장과 요약 조립을 담당
@Service
@RequiredArgsConstructor
public class VrStrategyDetailService {

    private final StrategyStore strategyStore;
    private final StrategyCycleStore strategyCycleStore;
    private final MarketCalendarPort marketCalendarPort; // 다음 롤오버일(due일 이전 마지막 거래일) 탐색
    private final Clock clock; // 롤오버일이 이미 지났는지 판정(KST 오늘)

    public StrategyVrDetail saveVersionDetail(UUID strategyVersionId, Integer intervalWeeks,
                                       BigDecimal bandWidth, Integer recurringAmount, VrRampParams ramp) {
        int normalizedRecurringAmount = recurringAmount != null ? recurringAmount : 0;
        return strategyStore.saveVrDetail(
                new StrategyVrDetail(strategyVersionId, intervalWeeks, bandWidth, normalizedRecurringAmount,
                        ramp.initialGradient(), ramp.gGraceWeeks(), ramp.gStepWeeks(), ramp.gMax(),
                        ramp.initialPoolLimitRate(), ramp.pGraceWeeks(), ramp.pStepWeeks(), ramp.poolLimitFloor()));
    }

    public StrategyCycleVrDetail saveInitialCycleDetail(UUID cycleId, BigDecimal initialValue, StrategyVrDetail vrDetail) {
        BigDecimal initialV = initialValue != null ? initialValue : BigDecimal.ZERO;
        return strategyCycleStore.saveVrDetail(
                new StrategyCycleVrDetail(cycleId, initialV, vrDetail.gradientAt(0), vrDetail.poolLimitRateAt(0), 0L)); // 최초 사이클 = 램프 0주
    }

    // vrDetail = 활성(최신) 버전 — 표시 설정·다음 롤오버 램프 값, cycleDetail = 현재 사이클이 열린 버전 — 다음 롤오버 예정일
    public VrSummary buildSummary(StrategyVrDetail vrDetail, StrategyVrDetail cycleDetail, StrategyCycleVrDetail cycleVr,
                                          BigDecimal openingPool, BigDecimal currentPool, @Nullable LocalDate rolloverBaseDate,
                                          @Nullable LocalDate firstCycleStart) {
        if (openingPool == null) {
            throw new IllegalStateException("VR 시작 포지션이 없습니다.");
        }
        BigDecimal poolLimit = StrategyVrDetail.poolLimitOf(openingPool, cycleVr.poolLimitRate());
        // 다음 롤오버 예정일 — VrCycleRolloverService와 같은 규칙: 사이클이 열린 버전 주기의 due일 이전(당일 포함) 마지막 거래일, 캘린더가 없으면 due일
        // 롤오버일이 이미 여러 번 지난 전략(장기 정지)은 가장 최근에 지난 롤오버일 — 재개하면 그 날짜로 한 번에 넘어간다
        VrRolloverSchedule schedule = VrRolloverSchedule.next(cycleDetail, vrDetail, rolloverBaseDate, LocalDate.now(clock), marketCalendarPort);
        // 다음 롤오버 예정값 — 롤오버와 같은 램프 시계(현재 사이클 램프 주수 + 사이클이 열린 버전 주기)로 미리 계산, 램프 값(G·pool 상한)은 활성 버전
        // 램프 주수가 없는 사이클(컬럼 도입 전 이미지가 만든 행)만 최초 사이클 시작일부터 due일까지 일수 반올림으로 대신한다
        Long weeksAtNext = null;
        if (schedule != null && cycleVr.rampWeeks() != null) {
            weeksAtNext = cycleVr.rampWeeks() + schedule.weeks();
        } else if (schedule != null && firstCycleStart != null) {
            weeksAtNext = StrategyVrDetail.rampWeeksAtDue(firstCycleStart, schedule.dueDate());
        }
        return new VrSummary(
                cycleVr.value(), vrDetail.bandWidth(), vrDetail.intervalWeeks(),
                vrDetail.recurringAmount(), poolLimit, currentPool, cycleVr.poolLimitRate(), cycleVr.gradient(),
                vrDetail.initialGradient(), vrDetail.gGraceWeeks(), vrDetail.gStepWeeks(), vrDetail.gMax(),
                vrDetail.initialPoolLimitRate(), vrDetail.pGraceWeeks(), vrDetail.pStepWeeks(), vrDetail.poolLimitFloor(),
                schedule != null ? schedule.rolloverDate() : null,
                weeksAtNext != null ? vrDetail.gradientAt(weeksAtNext) : null,
                weeksAtNext != null ? vrDetail.poolLimitRateAt(weeksAtNext) : null);
    }
}
