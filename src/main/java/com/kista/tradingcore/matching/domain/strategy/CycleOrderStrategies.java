package com.kista.tradingcore.matching.domain.strategy;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import com.kista.shared.kernel.StrategyType;

// CycleOrderStrategy 구현체들을 cycleType() 키로 묶어 조회 — 서비스 레이어의 switch 분기를 대체
public class CycleOrderStrategies {

    private final Map<StrategyType, CycleOrderStrategy<?>> byType;

    public CycleOrderStrategies(List<CycleOrderStrategy<?>> strategies) {
        this.byType = strategies.stream()
                .collect(java.util.stream.Collectors.toUnmodifiableMap(
                        CycleOrderStrategy::cycleType, Function.identity()));
    }

    public CycleOrderStrategy<?> of(StrategyType type) {
        CycleOrderStrategy<?> s = byType.get(type);
        if (s == null) throw new IllegalStateException("전략 유형(%s)의 주문 생성 전략이 등록되어 있지 않습니다.".formatted(type));
        return s;
    }
}
