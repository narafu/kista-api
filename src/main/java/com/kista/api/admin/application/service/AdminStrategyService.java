package com.kista.api.admin.application.service;

import com.kista.api.admin.application.port.output.AuditLogPort;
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
    private final AuditLogPort auditLogPort;

    public void pauseStrategy(UUID adminId, UUID accountId, UUID strategyId) {
        strategyService.adminStatusChangeOwner(accountId, strategyId, StrategyStatus.PAUSED)
                .ifPresent(ownerId -> strategyService.pause(strategyId, ownerId));
        auditLogPort.log(adminId, "STRATEGY_PAUSE", "STRATEGY", strategyId,
                Map.of("accountId", accountId.toString()));
    }

    public void resumeStrategy(UUID adminId, UUID accountId, UUID strategyId) {
        strategyService.adminStatusChangeOwner(accountId, strategyId, StrategyStatus.ACTIVE)
                .ifPresent(ownerId -> strategyService.resume(strategyId, ownerId));
        auditLogPort.log(adminId, "STRATEGY_RESUME", "STRATEGY", strategyId,
                Map.of("accountId", accountId.toString()));
    }
}
