package com.kista.tradingcore.trading.domain.model;

import java.math.BigDecimal;
import java.util.Collection;

// VR 개장 pool — 사이클 매수 한도(poolLimit)의 기준 예수금
public final class VrOpeningPool {

    private VrOpeningPool() {
    }

    // 개장 행 예수금에서 그 행에 in-place로 들어간 현금 추가·인출을 되돌린 값 — 사이클 중 현금 조정은 날짜와 상관없이 다음 롤오버 pool부터 반영
    // RESET(VR 시작 전 재설정·시드 수정)은 개장 원장을 다시 정한 것이라 되돌리지 않는다
    public static BigDecimal of(CyclePosition opening, Collection<CycleCapitalEvent> cycleEvents) {
        BigDecimal adjustedAfterOpen = cycleEvents.stream()
                .filter(e -> e.kind() != CycleCapitalEvent.Kind.RESET)
                .filter(e -> opening.id() != null && opening.id().equals(e.cyclePositionId()))
                .map(CycleCapitalEvent::depositDelta)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        return opening.deposit().subtract(adjustedAfterOpen);
    }
}
