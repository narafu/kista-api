package com.kista.tradingcore.trading.domain.model;

import com.kista.shared.platform.time.TimeZones;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.function.Function;

// VR 개장 pool — 사이클 매수 한도(poolLimit)의 기준 예수금
public final class VrOpeningPool {

    private VrOpeningPool() {
    }

    // 개장 행 예수금에서 사이클 시작 뒤 그 행에 in-place로 들어간 현금 추가·인출을 되돌린 값 — 사이클 중 현금 조정은 날짜와 상관없이 다음 롤오버 pool부터 반영
    // 시작 전(첫 매매 거래일 전) 조정과 RESET(VR 시작 전 재설정·시드 수정)은 개장 원장을 다시 정한 것이라 되돌리지 않는다
    // tradeDateAt: 시각 → 그 시각의 거래일 — VR 시작 전 재설정과 같은 기준(SessionTradeDates.nextTradeDate + hasStartedBy). 시작일 당일 조정에만 부른다
    public static BigDecimal of(StrategyCycle cycle, CyclePosition opening, Collection<CycleCapitalEvent> cycleEvents,
                                Function<Instant, LocalDate> tradeDateAt) {
        BigDecimal adjustedAfterStart = cycleEvents.stream()
                .filter(e -> e.kind() != CycleCapitalEvent.Kind.RESET)
                .filter(e -> opening.id() != null && opening.id().equals(e.cyclePositionId()))
                .filter(e -> afterStart(cycle, e.occurredAt(), tradeDateAt))
                .map(CycleCapitalEvent::depositDelta)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return opening.deposit().subtract(adjustedAfterStart);
    }

    // 거래일은 그 시각의 KST 날짜이거나 다음 날이다 — KST 날짜가 시작일과 다르면 세션 조회 없이 판정되고(앞이면 시작 전, 뒤면 시작 후),
    // 시작일 당일 조정만 실제 마감 경계로 갈린다
    private static boolean afterStart(StrategyCycle cycle, Instant at, Function<Instant, LocalDate> tradeDateAt) {
        LocalDate kstDate = at.atZone(TimeZones.KST).toLocalDate();
        if (!kstDate.equals(cycle.startDate())) {
            return kstDate.isAfter(cycle.startDate());
        }
        return cycle.hasStartedBy(tradeDateAt.apply(at));
    }
}
