package com.kista.api.ops.application.service;

import com.kista.api.ops.adapter.out.persistence.audit.AuditLogStore;
import com.kista.api.ops.domain.model.AuditAction;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.tradingcore.trading.application.service.StrategyService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.util.Map;
import java.util.UUID;

// 관리자 전략 상태 변경 — @Transactional을 두지 않는다. pause는 증권사 주문 취소 HTTP를 포함해 NOT_SUPPORTED이고,
// resume은 StrategyService 프록시의 자체 트랜잭션이 필요해 두 메서드를 프록시로 직접 부르며, 감사 로그는 그 커밋 뒤에 남긴다
@Service
@RequiredArgsConstructor
public class AdminStrategyService {

    private final StrategyService strategyService;
    private final AuditLogStore auditLogStore;

    public void pauseStrategy(UUID adminId, UUID accountId, UUID strategyId) {
        // 이미 PAUSED면 owner가 비어 아무것도 바꾸지 않는다 — 바뀐 게 없으니 감사 기록도 남기지 않는다
        strategyService.adminStatusChangeOwner(accountId, strategyId, StrategyStatus.PAUSED)
                .ifPresent(ownerId -> {
                    strategyService.pause(strategyId, ownerId);
                    audit(adminId, AuditAction.STRATEGY_PAUSE, accountId, strategyId);
                });
    }

    public void resumeStrategy(UUID adminId, UUID accountId, UUID strategyId) {
        strategyService.adminStatusChangeOwner(accountId, strategyId, StrategyStatus.ACTIVE)
                .ifPresent(ownerId -> {
                    strategyService.resume(strategyId, ownerId);
                    audit(adminId, AuditAction.STRATEGY_RESUME, accountId, strategyId);
                });
    }

    private void audit(UUID adminId, AuditAction action, UUID accountId, UUID strategyId) {
        auditLogStore.log(adminId, action, strategyId, Map.of("accountId", accountId.toString()));
    }
}
