package com.kista.tradingcore.trading.application.port.output;

import org.springframework.modulith.NamedInterface;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategySummary;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// 다른 모듈(stats·ops)이 읽는 메서드만 공개한다 — trading 안에서는 StrategyStore를 직접 쓴다
@NamedInterface("api")
public interface StrategyPort {
    // 없으면 NoSuchElementException
    Strategy findByIdOrThrow(UUID strategyId);

    List<Strategy> findByAccountId(UUID accountId); // 보관(ARCHIVED) 포함 — 통계가 공유하므로 보관 제외는 호출부 필터로 한다

    // 여러 계좌 ID → 전략 목록 배치 조회 (관리자 계좌 목록용) — 보관 포함, 필터를 넣으면 통계에서 보관 전략 성과가 사라진다
    Map<UUID, List<Strategy>> findByAccountIds(Collection<UUID> accountIds);

    // strategy_cycle.id → strategyId + strategy.type 배치 조회 (관리자 거래내역용 — admin이 자체 조립)
    Map<UUID, StrategySummary> findSummariesByCycleIds(Collection<UUID> cycleIds);

    // strategyId 집합 → 전략 배치 조회 (이력 entry의 ticker·type 조립용)
    Map<UUID, Strategy> findAllByIds(Collection<UUID> strategyIds);
}
