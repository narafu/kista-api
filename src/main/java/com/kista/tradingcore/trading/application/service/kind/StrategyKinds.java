package com.kista.tradingcore.trading.application.service.kind;

import com.kista.shared.kernel.StrategyType;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

// StrategyKind 구현을 type() 키로 묶어 조회 — 등록되지 않은 종류는 즉시 실패
@Component
public class StrategyKinds {

    private final Map<StrategyType, StrategyKind> byType;

    public StrategyKinds(List<StrategyKind> kinds) {
        this.byType = kinds.stream().collect(Collectors.toUnmodifiableMap(StrategyKind::type, Function.identity()));
    }

    public StrategyKind of(StrategyType type) {
        StrategyKind kind = byType.get(type);
        if (kind == null) throw new IllegalStateException("전략 종류 핸들러가 등록되어 있지 않습니다.");
        return kind;
    }
}
