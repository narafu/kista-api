package com.kista.tradingcore.trading.application.service;

import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.trading.application.port.output.CyclePositionPort;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.application.port.output.StrategyVersionPort;
import com.kista.tradingcore.trading.application.service.kind.DetailRequest;
import com.kista.tradingcore.trading.application.service.kind.StrategyKinds;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.KindDetail;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyDetail;
import com.kista.tradingcore.trading.domain.model.StrategyVersion;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

// StrategyDetail 조립 SSOT — 조회(StrategyService)와 등록(StrategyCreationService)이 공용해 POST 응답과 GET 값이 어긋나지 않는다
// 공통 값만 직접 읽고 종류별 상세는 StrategyKind.loadDetails가 만든다. 트랜잭션은 호출측을 그대로 탄다(@Transactional 없음)
@Component
@RequiredArgsConstructor
class StrategyDetailAssembler {

    private final StrategyVersionPort strategyVersionPort;
    private final StrategyCycleStore strategyCycleStore;
    private final CyclePositionPort cyclePositionPort;
    private final StrategyKinds kinds; // 종류별 상세 조회

    // 단건도 배치 경로를 탄다 — 목록과 상세의 값이 갈리지 않는다
    StrategyDetail toDetail(Strategy strategy, Currency currency) {
        return toDetails(List.of(strategy), Map.of(strategy.accountId(), currency)).getFirst();
    }

    // 공통 값을 배치로 읽고 종류별로 묶어 상세를 조회한 뒤 전략별로 조립한다 (전략 수와 무관한 상수 쿼리 수)
    List<StrategyDetail> toDetails(List<Strategy> strategies, Map<UUID, Currency> currencyByAccountId) {
        if (strategies.isEmpty()) return List.of();
        List<UUID> strategyIds = strategies.stream().map(Strategy::id).toList();
        Map<UUID, StrategyCycle> latestCycles = strategyCycleStore.findLatestByStrategyIds(strategyIds);
        Map<UUID, CyclePosition> latestPositions = cyclePositionPort.findLatestByCycleIds(
                latestCycles.values().stream().map(StrategyCycle::id).toList());
        Map<UUID, StrategyVersion> activeVersions = strategyVersionPort.findActiveByStrategyIds(strategyIds);

        List<DetailRequest> requests = strategies.stream().map(strategy -> {
            StrategyCycle latestCycle = latestCycles.get(strategy.id());
            StrategyVersion activeVersion = activeVersions.get(strategy.id());
            return new DetailRequest(strategy,
                    activeVersion == null ? null : activeVersion.id(),
                    latestCycle,
                    latestCycle == null ? null : latestPositions.get(latestCycle.id()),
                    currencyByAccountId.get(strategy.accountId()));
        }).toList();

        Map<StrategyType, List<DetailRequest>> requestsByType = requests.stream()
                .collect(Collectors.groupingBy(r -> r.strategy().type()));
        Map<UUID, KindDetail> kindDetails = new HashMap<>();
        requestsByType.forEach((type, sameKind) -> kindDetails.putAll(kinds.of(type).loadDetails(sameKind)));

        return requests.stream()
                .map(r -> assemble(r, kindDetails.getOrDefault(r.strategy().id(), new KindDetail.None())))
                .toList();
    }

    // 이미 조회된 입력들을 조합만 하는 순수 조립 메서드
    private static StrategyDetail assemble(DetailRequest request, KindDetail kind) {
        Currency currency = request.currency();
        Optional<StrategyCycle> latestCycle = Optional.ofNullable(request.latestCycle());
        Optional<CyclePosition> latestPosition = Optional.ofNullable(request.latestPosition());

        // 응답 금액은 계좌 통화 자릿수로 반올림 — 없으면 null 유지
        BigDecimal initialDeposit = Optional.ofNullable(
                kind.initialDeposit(latestCycle.map(StrategyCycle::startAmount).orElse(null))).map(currency::round).orElse(null);

        // 진행 중 사이클 여부 — CapitalLedgerService NO_ACTIVE_CYCLE 거절 조건(사이클 없음·최신 사이클 종료)의 반대
        boolean cycleInProgress = latestCycle.map(cycle -> !cycle.isEnded()).orElse(false);

        // 장부 예수금은 내림 — 인출 상한이라 반올림하면 표시액을 그대로 요청해도 거절될 수 있다(CapitalLedgerService 인출 거절 문장과 같은 절사). 행위 판정도 이 값을 쓴다
        return new StrategyDetail(request.strategy(), initialDeposit,
                latestCycle.map(StrategyCycle::startDate).orElse(null),
                latestPosition.map(pos -> pos.toBalance().wholeShares()).orElse(null),
                kind, cycleInProgress,
                latestPosition.map(CyclePosition::deposit).map(currency::truncate).orElse(null),
                latestPosition.map(CyclePosition::avgPrice).orElse(null), null);
    }
}
