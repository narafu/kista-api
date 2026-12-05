package com.kista.api.admin.application.service;

import com.kista.api.admin.application.port.output.AuditLogPort;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.tradingcore.trading.application.service.StrategyService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AdminStrategyServiceTest {

    @Mock StrategyService strategyService;
    @Mock AuditLogPort auditLogPort;

    @InjectMocks AdminStrategyService service;

    private static final UUID ADMIN_ID = UUID.randomUUID();
    private static final UUID ACCOUNT_ID = UUID.randomUUID();
    private static final UUID STRATEGY_ID = UUID.randomUUID();
    private static final UUID OWNER_ID = UUID.randomUUID();

    @Test
    void pauseStrategy_검증된_소유자로_pause를_부르고_감사로그를_남긴다() {
        when(strategyService.adminStatusChangeOwner(ACCOUNT_ID, STRATEGY_ID, StrategyStatus.PAUSED)).thenReturn(Optional.of(OWNER_ID));

        service.pauseStrategy(ADMIN_ID, ACCOUNT_ID, STRATEGY_ID);

        verify(strategyService).pause(STRATEGY_ID, OWNER_ID);
        verify(auditLogPort).log(ADMIN_ID, "STRATEGY_PAUSE", "STRATEGY", STRATEGY_ID, Map.of("accountId", ACCOUNT_ID.toString()));
    }

    @Test
    void resumeStrategy_검증된_소유자로_resume을_부르고_감사로그를_남긴다() {
        when(strategyService.adminStatusChangeOwner(ACCOUNT_ID, STRATEGY_ID, StrategyStatus.ACTIVE)).thenReturn(Optional.of(OWNER_ID));

        service.resumeStrategy(ADMIN_ID, ACCOUNT_ID, STRATEGY_ID);

        verify(strategyService).resume(STRATEGY_ID, OWNER_ID);
        verify(auditLogPort).log(ADMIN_ID, "STRATEGY_RESUME", "STRATEGY", STRATEGY_ID, Map.of("accountId", ACCOUNT_ID.toString()));
    }

    @Test
    void 이미_같은_상태면_pause_resume을_부르지_않고_감사로그만_남긴다() {
        when(strategyService.adminStatusChangeOwner(ACCOUNT_ID, STRATEGY_ID, StrategyStatus.PAUSED)).thenReturn(Optional.empty());

        service.pauseStrategy(ADMIN_ID, ACCOUNT_ID, STRATEGY_ID);

        verify(strategyService, never()).pause(any(), any());
        verify(strategyService, never()).resume(any(), any());
        verify(auditLogPort).log(ADMIN_ID, "STRATEGY_PAUSE", "STRATEGY", STRATEGY_ID, Map.of("accountId", ACCOUNT_ID.toString()));
    }
}
