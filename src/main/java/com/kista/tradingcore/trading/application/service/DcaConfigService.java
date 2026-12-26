package com.kista.tradingcore.trading.application.service;

import java.util.NoSuchElementException;
import com.kista.tradingcore.account.domain.model.Account;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.matching.domain.model.DcaStrategyConfig;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyCycleStore;
import com.kista.tradingcore.trading.adapter.out.persistence.StrategyStore;
import com.kista.tradingcore.trading.application.service.support.OwnedStrategy;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyAction;
import com.kista.tradingcore.trading.domain.model.StrategyVersion;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

// DCA 설정 수정 — 기존 사이클·주문의 strategy_version_id는 옛 버전(이력으로 남음, 현재 버전은 최대 version_no)을 그대로 가리키며, 실행 경로는 현재 버전을 직접 읽어 영향이 없다
@Service
@RequiredArgsConstructor
public class DcaConfigService {

    private final StrategyStore strategyStore;
    private final AccountPort accountPort;
    private final StrategyCycleStore strategyCycleStore; // 겹친 설정 변경 직렬화 — 같은 버전 번호를 두 번 잡지 않게 한다

    // DCA 규칙 설정 변경 — 새 strategy_version + 규칙 행, 사이클 유지. ruleKey null=신규 규칙, 기존 키는 보존(없는 키는 400)
    @Transactional
    public void updateConfig(UUID strategyId, UUID requesterId, DcaStrategyConfig requested) {
        strategyCycleStore.lockLatestByStrategyId(strategyId); // 읽기·채번보다 먼저 — 기다린 요청은 앞선 요청의 규칙 키와 버전 번호를 본다
        OwnedStrategy owned = OwnedStrategy.load(strategyStore, accountPort, strategyId, requesterId);
        Strategy strategy = owned.strategy();
        Account account = owned.account();
        strategy.requireNotArchived();
        if (!StrategyAction.EDIT_DCA_CONFIG.supports(strategy.type())) throw new IllegalArgumentException("DCA 전략이 아닙니다."); // 지원 종류 SSOT — 응답 allowedActions 판정과 같은 기준
        DcaStrategyConfig current = strategyStore.findActiveDcaConfig(strategyId)
                .orElseThrow(() -> new NoSuchElementException("DCA 설정이 없습니다: " + strategyId));
        // ruleKey 확정 — 기존 키는 보존(같은 날 재발동 방지), null은 신규 UUID, 현재 버전에 없는 키는 400. 방향 변경도 허용(규칙 단위)
        DcaStrategyConfig config = requested.withAssignedKeys(current.ruleKeys());
        int nextVersionNo = strategyStore.nextVersionNo(strategyId);
        StrategyVersion version = strategyStore.saveVersion(new StrategyVersion(null, strategyId, nextVersionNo, null));
        strategyStore.saveDcaConfig(version.id(), config);
    }
}
