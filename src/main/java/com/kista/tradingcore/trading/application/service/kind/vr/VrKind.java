package com.kista.tradingcore.trading.application.service.kind.vr;

import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.application.service.SessionTradeDates;
import com.kista.tradingcore.matching.domain.strategy.PlanInput;
import com.kista.tradingcore.matching.domain.strategy.VrInput;
import com.kista.tradingcore.trading.application.port.output.CycleCapitalEventPort;
import com.kista.tradingcore.trading.application.port.output.CyclePositionPort;
import com.kista.tradingcore.trading.application.port.output.OrderPort;
import com.kista.tradingcore.trading.application.port.output.StrategyCycleVrPort;
import com.kista.tradingcore.trading.application.port.output.StrategyVrDetailPort;
import com.kista.tradingcore.trading.application.service.kind.PlanRequest;
import com.kista.tradingcore.trading.application.service.kind.StrategyKind;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyCycleVrDetail;
import com.kista.tradingcore.matching.domain.model.StrategyVrDetail;
import com.kista.tradingcore.trading.domain.model.VrOpeningPool;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;

// VR 종류 핸들러
@Component
@RequiredArgsConstructor
public class VrKind implements StrategyKind {

    private final StrategyCycleVrPort strategyCycleVrPort;    // VR 사이클 상세 (value·poolLimitRate)
    private final StrategyVrDetailPort strategyVrDetailPort;  // VR 전략 버전 상세 (bandWidth)
    private final OrderPort orderPort;                        // poolUsed 조회용
    private final CyclePositionPort cyclePositionPort;        // 개장 포지션
    private final CycleCapitalEventPort cycleCapitalEventPort; // 개장 pool 복원(개장 행에 들어간 현금 조정 되돌림)
    private final MarketCalendarPort marketCalendarPort;      // 개장 pool 시작 전 조정 판정용 거래일 계산

    @Override
    public StrategyType type() {
        return StrategyType.VR;
    }

    // 사이클·버전 상세를 DB에서 조회, 미존재 시 데이터 무결성 오류로 fail-fast
    @Override
    public PlanInput loadPlanInput(PlanRequest request) {
        StrategyCycle currentCycle = request.cycle();
        StrategyCycleVrDetail cycleVr = strategyCycleVrPort.findByCycleId(currentCycle.id())
                .orElseThrow(() -> new IllegalStateException("VR 사이클 상세가 없습니다."));
        StrategyVrDetail vrDetail = strategyVrDetailPort.findByStrategyVersionId(currentCycle.strategyVersionId())
                .orElseThrow(() -> new IllegalStateException("VR 전략 버전 상세가 없습니다."));
        BigDecimal poolUsed = orderPort.sumFilledBuyAmountByCycleId(currentCycle.id());
        // poolLimit(달러)은 개장 pool × 고정 poolLimitRate 스냅샷 — 시작 뒤 개장 행에 in-place로 들어간 현금 조정은 되돌린다(다음 롤오버부터 반영, 시작 전 조정은 바로 반영)
        CyclePosition openingPosition = cyclePositionPort.findFirstOne(currentCycle.id())
                .orElseThrow(() -> new IllegalStateException("VR 시작 포지션이 없습니다."));
        BigDecimal openingPool = VrOpeningPool.of(currentCycle, openingPosition,
                cycleCapitalEventPort.findByCycleIds(List.of(currentCycle.id())), SessionTradeDates.tradeDateResolver(marketCalendarPort));
        BigDecimal poolLimit = StrategyVrDetail.poolLimitOf(openingPool, cycleVr.poolLimitRate());
        // referencePrice: bootstrap·일반 사다리 캡 판정 공용 기준가 — currentPrice 없으면(preview) 전일종가로 대체
        BigDecimal referencePrice = request.currentPrice() != null ? request.currentPrice() : request.prevClosePrice();
        return new VrInput(
                cycleVr.value(), vrDetail.bandWidth(), poolLimit, poolUsed, referencePrice, request.currentPrice(),
                vrDetail.recurringAmount());
    }
}
