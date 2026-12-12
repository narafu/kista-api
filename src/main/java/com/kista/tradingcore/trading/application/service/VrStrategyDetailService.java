package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyCycleVrDetail;
import com.kista.tradingcore.matching.domain.model.StrategyVrDetail;
import com.kista.tradingcore.trading.domain.model.VrSummary;
import com.kista.tradingcore.trading.domain.creation.VrRampParams;
import com.kista.tradingcore.trading.application.port.output.StrategyCycleVrPort;
import com.kista.tradingcore.trading.application.port.output.StrategyVrDetailPort;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.application.service.SessionTradeDates;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import org.jspecify.annotations.Nullable;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

// VR 전략의 버전 상세·사이클 상세 저장과 요약 조립을 담당
@Service
@RequiredArgsConstructor
class VrStrategyDetailService {

    private final StrategyVrDetailPort strategyVrDetailPort;
    private final StrategyCycleVrPort strategyCycleVrPort;
    private final MarketCalendarPort marketCalendarPort; // 다음 롤오버일(due일 이전 마지막 거래일) 탐색

    StrategyVrDetail saveVersionDetail(UUID strategyVersionId, Integer intervalWeeks,
                                       BigDecimal bandWidth, Integer recurringAmount, VrRampParams ramp) {
        int normalizedRecurringAmount = recurringAmount != null ? recurringAmount : 0;
        return strategyVrDetailPort.save(
                new StrategyVrDetail(strategyVersionId, intervalWeeks, bandWidth, normalizedRecurringAmount,
                        ramp.initialGradient(), ramp.gGraceWeeks(), ramp.gStepWeeks(), ramp.gMax(),
                        ramp.initialPoolLimitRate(), ramp.pGraceWeeks(), ramp.pStepWeeks(), ramp.poolLimitFloor()));
    }

    StrategyCycleVrDetail saveInitialCycleDetail(UUID cycleId, BigDecimal initialValue, StrategyVrDetail vrDetail) {
        BigDecimal initialV = initialValue != null ? initialValue : BigDecimal.ZERO;
        return strategyCycleVrPort.save(
                new StrategyCycleVrDetail(cycleId, initialV, vrDetail.gradientAt(0), vrDetail.poolLimitRateAt(0)));
    }

    Optional<VrSummary> findSummary(UUID strategyId, Optional<StrategyCycle> latestCycle,
                                                    Optional<CyclePosition> openingPosition,
                                                    Optional<CyclePosition> latestPosition,
                                                    @Nullable LocalDate rolloverBaseDate,
                                                    @Nullable LocalDate firstCycleStart) {
        return strategyVrDetailPort.findActiveByStrategyId(strategyId)
                .flatMap(vrDetail -> latestCycle
                        .flatMap(cycle -> strategyCycleVrPort.findByCycleId(cycle.id())
                                .map(cycleVr -> {
                                    BigDecimal openingPool = openingPosition.map(CyclePosition::deposit).orElse(null);
                                    BigDecimal currentPool = latestPosition.map(CyclePosition::deposit).orElse(null);
                                    // due일은 사이클이 열린 버전의 주기로 정해진다(운영 중 재설정은 다음 롤오버부터 반영)
                                    StrategyVrDetail cycleDetail = cycle.strategyVersionId() == null || cycle.strategyVersionId().equals(vrDetail.strategyVersionId())
                                            ? vrDetail
                                            : strategyVrDetailPort.findByStrategyVersionId(cycle.strategyVersionId()).orElse(vrDetail);
                                    return buildSummary(vrDetail, cycleDetail, cycleVr, openingPool, currentPool, rolloverBaseDate, firstCycleStart);
                                })));
    }

    Map<UUID, StrategyVrDetail> findVrDetailsByVersionIds(Collection<UUID> strategyVersionIds) {
        return strategyVrDetailPort.findByStrategyVersionIds(strategyVersionIds);
    }

    Map<UUID, StrategyCycleVrDetail> findCycleVrDetailsByCycleIds(Collection<UUID> cycleIds) {
        return strategyCycleVrPort.findByCycleIds(cycleIds);
    }

    // vrDetail = 활성(최신) 버전 — 표시 설정·다음 롤오버 램프 값, cycleDetail = 현재 사이클이 열린 버전 — 다음 롤오버 예정일
    VrSummary buildSummary(StrategyVrDetail vrDetail, StrategyVrDetail cycleDetail, StrategyCycleVrDetail cycleVr,
                                          BigDecimal openingPool, BigDecimal currentPool, @Nullable LocalDate rolloverBaseDate,
                                          @Nullable LocalDate firstCycleStart) {
        if (openingPool == null) {
            throw new IllegalStateException("VR 시작 포지션이 없습니다.");
        }
        BigDecimal poolLimit = StrategyVrDetail.poolLimitOf(openingPool, cycleVr.poolLimitRate());
        // 다음 롤오버 예정일 — VrCycleRolloverService와 같은 규칙: due일(사이클이 열린 버전의 주기) 이전(당일 포함) 마지막 거래일, 캘린더가 없으면 due일
        LocalDate dueDate = cycleDetail.nextRolloverDate(rolloverBaseDate);
        LocalDate nextRolloverDate = dueDate == null ? null
                : SessionTradeDates.lastOpenOnOrBefore(dueDate, marketCalendarPort).orElse(dueDate);
        // 다음 롤오버 예정값 — 롤오버와 같은 램프 시계(최초 사이클 시작일부터 due일까지 경과 주수)로 미리 계산
        Long weeksAtNext = dueDate != null && firstCycleStart != null
                ? StrategyVrDetail.rampWeeks(firstCycleStart, dueDate) : null;
        return new VrSummary(
                cycleVr.value(), vrDetail.bandWidth(), vrDetail.intervalWeeks(),
                vrDetail.recurringAmount(), poolLimit, currentPool, cycleVr.poolLimitRate(), cycleVr.gradient(),
                vrDetail.initialGradient(), vrDetail.gGraceWeeks(), vrDetail.gStepWeeks(), vrDetail.gMax(),
                vrDetail.initialPoolLimitRate(), vrDetail.pGraceWeeks(), vrDetail.pStepWeeks(), vrDetail.poolLimitFloor(),
                nextRolloverDate,
                weeksAtNext != null ? vrDetail.gradientAt(weeksAtNext) : null,
                weeksAtNext != null ? vrDetail.poolLimitRateAt(weeksAtNext) : null);
    }
}
