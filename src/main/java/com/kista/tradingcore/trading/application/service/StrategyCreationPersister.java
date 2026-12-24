package com.kista.tradingcore.trading.application.service;

import com.kista.tradingcore.trading.application.port.output.CyclePositionPort;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.application.port.output.StrategyPort;
import com.kista.tradingcore.trading.application.port.output.StrategyVersionPort;
import com.kista.tradingcore.trading.application.service.kind.CreationDraft;
import com.kista.tradingcore.trading.application.service.kind.CreationSaved;
import com.kista.tradingcore.trading.application.service.kind.StrategyKinds;
import com.kista.tradingcore.trading.domain.creation.ResolvedCreation;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.tradingcore.trading.domain.model.StrategyVersion;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

// 신규 전략 저장(strategy·version·cycle·position + 종류별 상세)의 트랜잭션 경계 —
// StrategyCreationService.register는 증권사 호출 때문에 NOT_SUPPORTED라, 저장만 이 빈의 @Transactional 하나로 묶는다.
// 같은 클래스 내부 호출은 프록시를 우회하므로(self-invocation) 별도 빈으로 분리했다.
@Component
@RequiredArgsConstructor
class StrategyCreationPersister {

    private final StrategyPort strategyPort;
    private final StrategyVersionPort strategyVersionPort;
    private final StrategyCycleStore strategyCycleStore;
    private final CyclePositionPort cyclePositionPort;
    private final StrategyKinds strategyKinds; // 종류별 버전·사이클 상세 저장

    @Transactional
    Strategy persist(CreationDraft d) {
        ResolvedCreation resolved = d.resolved();
        // strategy → strategy_versions
        Strategy saved = strategyPort.save(new Strategy(null, d.accountId(), d.type(), StrategyStatus.ACTIVE, resolved.ticker(), d.cycleRestart()));
        StrategyVersion version = strategyVersionPort.save(
                new StrategyVersion(null, saved.id(), strategyVersionPort.nextVersionNo(saved.id()), null)
        );

        // strategy_cycles → cycle_positions
        // startAmount 산출 규칙은 호출부(StrategyCreationService) 소유
        StrategyCycle cycle = strategyCycleStore.save(StrategyCycle.start(saved.id(), version.id(), d.startAmount(), d.openAmount(), d.scheduledStart()));

        // DCA는 marketPrice 없음(closingPrice null) — 시작 원장 = 초기 보유·평단, 예수금 0
        CyclePosition initialPosition = d.initialHoldings().signum() > 0
                ? cyclePositionPort.save(CyclePosition.bootstrapSnapshot(
                        cycle.id(), d.initialDeposit(), d.initialHoldings(), d.initialAvgPrice(), d.marketPrice()))
                : cyclePositionPort.save(CyclePosition.initialSnapshot(cycle.id(), d.initialDeposit()));

        // 종류별 버전 상세 → 사이클 상세 (PRIVACY는 없음)
        strategyKinds.of(saved.type()).saveCreationDetail(new CreationSaved(saved, version, cycle, initialPosition), d);
        return saved;
    }
}
