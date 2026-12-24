package com.kista.tradingcore.trading.application.service.kind.dca;

import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.matching.domain.model.DcaStrategyConfig;
import com.kista.tradingcore.matching.domain.strategy.DcaInput;
import com.kista.tradingcore.matching.domain.strategy.PlanInput;
import com.kista.tradingcore.trading.adapter.out.persistence.DcaExecutionStore;
import com.kista.tradingcore.trading.application.port.output.StrategyDcaDetailPort;
import com.kista.tradingcore.trading.application.service.DcaSummaryAssembler;
import com.kista.tradingcore.trading.application.service.kind.CreationDraft;
import com.kista.tradingcore.trading.application.service.kind.CreationSaved;
import com.kista.tradingcore.trading.application.service.kind.DetailRequest;
import com.kista.tradingcore.trading.application.service.kind.PlanRequest;
import com.kista.tradingcore.trading.application.service.kind.StrategyKind;
import com.kista.tradingcore.trading.domain.model.CyclePosition;
import com.kista.tradingcore.trading.domain.model.DcaExecution;
import com.kista.tradingcore.trading.domain.model.KindDetail;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

// DCA 종류 핸들러 — 회차 입력은 호출부(DcaPlanInputCollector)가 수집해 넘긴다, 없으면 빈 입력
@Component
@RequiredArgsConstructor
public class DcaKind implements StrategyKind {

    private final StrategyDcaDetailPort dcaDetailPort;     // 버전별 규칙 저장·활성 설정 조회
    private final DcaExecutionStore dcaExecutionStore;       // 규칙별 최근 회차
    private final DcaSummaryAssembler dcaSummaryAssembler; // 다음 실행 예정일 계산
    private final Clock clock;                             // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    @Override
    public StrategyType type() {
        return StrategyType.DCA;
    }

    @Override
    public PlanInput loadPlanInput(PlanRequest request) {
        return request.dcaInputs() == null ? DcaInput.EMPTY : request.dcaInputs();
    }

    // DCA 버전 규칙 (ruleKey는 호출부가 확정). 사이클 상세 없음
    @Override
    public void saveCreationDetail(CreationSaved saved, CreationDraft draft) {
        dcaDetailPort.save(saved.version().id(), draft.dca());
    }

    // 규칙별 배치가 판정 가능한 첫 거래일부터 다음 실행 예정일 계산 + 원장 보유·평단. 설정이나 사이클이 없으면 상세 없음
    @Override
    public Map<UUID, KindDetail> loadDetails(List<DetailRequest> requests) {
        List<UUID> strategyIds = requests.stream().map(r -> r.strategy().id()).toList();
        Map<UUID, DcaStrategyConfig> configs = dcaDetailPort.findActiveByStrategyIds(strategyIds);
        Map<UUID, Map<String, DcaExecution>> lastByRule = dcaExecutionStore.findLatestByStrategyIds(strategyIds);
        Map<UUID, KindDetail> details = new HashMap<>();
        for (DetailRequest r : requests) {
            UUID strategyId = r.strategy().id();
            DcaStrategyConfig config = configs.get(strategyId);
            if (config == null || r.latestCycle() == null) continue;
            CyclePosition ledger = r.latestPosition();
            details.put(strategyId, new KindDetail.Dca(dcaSummaryAssembler.assemble(config,
                    lastByRule.getOrDefault(strategyId, Map.of()), r.latestCycle().startDate(), r.currency(),
                    LocalDateTime.now(clock), ledger == null ? null : ledger.holdings(), ledger == null ? null : ledger.avgPrice())));
        }
        return details;
    }
}
