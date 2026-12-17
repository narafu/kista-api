package com.kista.tradingcore.notify.adapter.out.gateway;

import com.kista.tradingcore.support.TradingFixtures;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.trading.domain.model.TradingUserProfile;
import com.kista.tradingcore.trading.application.event.CycleCompletedEvent;
import com.kista.tradingcore.trading.application.event.NewCycleStartedEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.trading.domain.model.CycleRestartPolicy;

@ExtendWith(MockitoExtension.class)
class CycleLifecycleNotifierTest {

    @Mock TradingUserNotificationAdapter userNotificationAdapter;
    @Mock TradingUserProfilePort userProfilePort;

    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID ACCOUNT_ID = UUID.randomUUID();
    private static final String ACCOUNT_NICKNAME = "테스트계좌";
    private static final TradingUserProfile PROFILE = new TradingUserProfile(USER_ID, Map.of(), "token", "chat");

    @Test
    void onCycleCompleted_notifiesUserOfCycleCompletion() {
        when(userProfilePort.findByUserId(USER_ID)).thenReturn(Optional.of(PROFILE));
        CycleLifecycleNotifier notifier = new CycleLifecycleNotifier(userNotificationAdapter, userProfilePort);
        CycleCompletedEvent event = new CycleCompletedEvent(USER_ID, ACCOUNT_ID, ACCOUNT_NICKNAME,
                StrategyType.INFINITE, StrategyTicker.SOXL, TradingFixtures.REINVEST_NONE);

        notifier.onCycleCompleted(event);

        verify(userNotificationAdapter).notifyCycleCompleted(PROFILE, ACCOUNT_NICKNAME,
                StrategyType.INFINITE, StrategyTicker.SOXL, TradingFixtures.REINVEST_NONE);
    }

    @Test
    void onNewCycleStarted_notifiesUserOfNewCycle() {
        when(userProfilePort.findByUserId(USER_ID)).thenReturn(Optional.of(PROFILE));
        CycleLifecycleNotifier notifier = new CycleLifecycleNotifier(userNotificationAdapter, userProfilePort);
        BigDecimal initialDeposit = new BigDecimal("1000.00");
        NewCycleStartedEvent event = new NewCycleStartedEvent(USER_ID, ACCOUNT_ID, ACCOUNT_NICKNAME,
                StrategyType.INFINITE, StrategyTicker.SOXL, initialDeposit);

        notifier.onNewCycleStarted(event);

        verify(userNotificationAdapter).notifyNewCycleStarted(PROFILE, ACCOUNT_NICKNAME,
                StrategyType.INFINITE, StrategyTicker.SOXL, initialDeposit);
    }
}
