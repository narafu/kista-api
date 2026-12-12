package com.kista.tradingcore.notify.adapter.out.gateway;

import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.trading.domain.model.TradingUserProfile;
import com.kista.tradingcore.notify.application.port.output.TradingNotifyPort;
import com.kista.tradingcore.notify.application.port.output.TradingUserNotificationPort;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.trading.application.event.BatchInterruptedEvent;
import com.kista.tradingcore.trading.application.event.InsufficientBalanceEvent;
import com.kista.tradingcore.trading.application.event.MarketClosedEvent;
import com.kista.tradingcore.trading.application.event.MarketCloseEvent;
import com.kista.tradingcore.trading.application.event.MarketOpenEvent;
import com.kista.tradingcore.trading.application.event.StrategyAutoPausedEvent;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.kista.shared.kernel.StrategyType;

// trading이 발행하는 관리자/사용자 알림 이벤트 7종이 TradingNotifyPort/TradingUserNotificationPort로 정확히 라우팅되는지 검증
@ExtendWith(MockitoExtension.class)
class TradingAlertNotifierTest {

    @Mock TradingNotifyPort notifyPort;
    @Mock TradingUserNotificationPort userNotificationPort;
    @Mock TradingUserProfilePort userProfilePort;

    private final UUID userId = UUID.randomUUID();
    private final UUID accountId = UUID.randomUUID();
    private final String accountNickname = "테스트계좌";
    private final TradingUserProfile profile = new TradingUserProfile(userId, Map.of(), "token", "chat");

    private TradingAlertNotifier notifier() {
        return new TradingAlertNotifier(notifyPort, userNotificationPort, userProfilePort);
    }

    @Test
    void onTradingError_adminPath_callsNotifyPortWhenUserIsNull() {
        notifier().onTradingError(new TradingErrorEvent(null, "배치 오류"));

        verify(notifyPort).notifyError(argThat(e -> "배치 오류".equals(e.getMessage())));
        verify(userNotificationPort, never()).notifyError(any(), any());
    }

    @Test
    void onTradingError_userPath_callsUserNotificationPortWhenUserPresent() {
        when(userProfilePort.findByUserId(userId)).thenReturn(Optional.of(profile));

        notifier().onTradingError(new TradingErrorEvent(userId, "사용자 매매 오류"));

        verify(userNotificationPort).notifyError(eq(profile), argThat(e -> "사용자 매매 오류".equals(e.getMessage())));
        verify(notifyPort, never()).notifyError(any());
    }

    @Test
    void onInsufficientBalance_adminPath_callsNotifyPortWithScalars() {
        BigDecimal deposit = new BigDecimal("100.00");

        notifier().onInsufficientBalance(new InsufficientBalanceEvent(null, accountId, accountNickname,
                0, deposit, StrategyTicker.SOXL, null, 0, false, null));

        verify(notifyPort).notifyInsufficientBalance(0, deposit, StrategyTicker.SOXL);
        verify(userNotificationPort, never()).notifyInsufficientBalance(any(), any(), any(), any(), anyInt(), anyBoolean(), any());
    }

    @Test
    void onInsufficientBalance_userPath_callsUserNotificationPortWithStrategyType() {
        when(userProfilePort.findByUserId(userId)).thenReturn(Optional.of(profile));

        notifier().onInsufficientBalance(
                new InsufficientBalanceEvent(userId, accountId, accountNickname, 0, null, StrategyTicker.SOXL, StrategyType.INFINITE, 0, false, OrderDirection.BUY));

        verify(userNotificationPort).notifyInsufficientBalance(profile, accountNickname, StrategyType.INFINITE, StrategyTicker.SOXL, 0, false, OrderDirection.BUY);
        verify(notifyPort, never()).notifyInsufficientBalance(anyInt(), any(), any());
    }

    @Test
    void onInsufficientBalance_userPath_forwardsFailedCountAndPartialFlag() {
        when(userProfilePort.findByUserId(userId)).thenReturn(Optional.of(profile));

        notifier().onInsufficientBalance(
                new InsufficientBalanceEvent(userId, accountId, accountNickname, 0, null, StrategyTicker.SOXL, StrategyType.INFINITE, 2, true, OrderDirection.BUY));

        verify(userNotificationPort).notifyInsufficientBalance(profile, accountNickname, StrategyType.INFINITE, StrategyTicker.SOXL, 2, true, OrderDirection.BUY);
    }

    @Test
    void onInsufficientBalance_userPath_forwardsSellDirection() {
        when(userProfilePort.findByUserId(userId)).thenReturn(Optional.of(profile));

        notifier().onInsufficientBalance(
                new InsufficientBalanceEvent(userId, accountId, accountNickname, 0, null, StrategyTicker.SOXL, StrategyType.INFINITE, 1, false, OrderDirection.SELL));

        verify(userNotificationPort).notifyInsufficientBalance(profile, accountNickname, StrategyType.INFINITE, StrategyTicker.SOXL, 1, false, OrderDirection.SELL);
    }

    @Test
    void onInsufficientBalance_legacyEventWithoutDirection_treatedAsBuy() {
        when(userProfilePort.findByUserId(userId)).thenReturn(Optional.of(profile));

        notifier().onInsufficientBalance(
                new InsufficientBalanceEvent(userId, accountId, accountNickname, 0, null, StrategyTicker.SOXL, StrategyType.INFINITE, 1, false, null));

        verify(userNotificationPort).notifyInsufficientBalance(profile, accountNickname, StrategyType.INFINITE, StrategyTicker.SOXL, 1, false, OrderDirection.BUY);
    }

    @Test
    void onStrategyAutoPaused_notifies_user_only() {
        when(userProfilePort.findByUserId(userId)).thenReturn(Optional.of(profile));
        BigDecimal seed = new BigDecimal("12.34");
        BigDecimal price = new BigDecimal("60.00");

        notifier().onStrategyAutoPaused(new StrategyAutoPausedEvent(
                userId, accountId, "메인", StrategyType.INFINITE, StrategyTicker.SOXL, seed, price));

        verify(userNotificationPort).notifyStrategyAutoPaused(profile, "메인", StrategyType.INFINITE, StrategyTicker.SOXL, seed, price);
        verifyNoInteractions(notifyPort);
    }

    @Test
    void onCycleRotationFailed_notifies_user_only() {
        when(userProfilePort.findByUserId(userId)).thenReturn(Optional.of(profile));

        notifier().onCycleRotationFailed(new com.kista.tradingcore.trading.application.event.CycleRotationFailedEvent(
                userId, accountId, "메인", StrategyType.INFINITE, StrategyTicker.SOXL));

        verify(userNotificationPort).notifyCycleRotationFailed(profile, "메인", StrategyType.INFINITE, StrategyTicker.SOXL);
        verifyNoInteractions(notifyPort);
    }

    @Test
    void onMarketClosed_callsNotifyPort() {
        notifier().onMarketClosed(new MarketClosedEvent());

        verify(notifyPort).notifyMarketClosed();
    }

    @Test
    void onMarketOpen_callsUserNotificationPort() {
        when(userProfilePort.findByUserId(userId)).thenReturn(Optional.of(profile));

        notifier().onMarketOpen(new MarketOpenEvent(userId));

        verify(userNotificationPort).notifyMarketOpen(profile);
    }

    @Test
    void onMarketClose_callsUserNotificationPort() {
        when(userProfilePort.findByUserId(userId)).thenReturn(Optional.of(profile));

        notifier().onMarketClose(new MarketCloseEvent(userId));

        verify(userNotificationPort).notifyMarketClose(profile);
    }

    @Test
    void onBatchInterrupted_callsUserNotificationPort() {
        when(userProfilePort.findByUserId(userId)).thenReturn(Optional.of(profile));

        notifier().onBatchInterrupted(new BatchInterruptedEvent(userId, accountId, accountNickname));

        verify(userNotificationPort).notifyBatchInterrupted(profile, accountNickname);
    }

    @Test
    void onDcaRoundSkipped_userPath_callsUserNotificationPort() {
        when(userProfilePort.findByUserId(userId)).thenReturn(Optional.of(profile));
        var event = new com.kista.tradingcore.trading.application.event.DcaRoundSkippedEvent(
                userId, accountNickname, StrategyTicker.UPRO,
                2, com.kista.shared.kernel.OrderDirection.BUY, java.time.LocalDate.of(2026, 10, 14),
                com.kista.shared.kernel.DcaSkipReason.BELOW_ONE_SHARE, "x");

        notifier().onDcaRoundSkipped(event);

        verify(userNotificationPort).notifyDcaRoundSkipped(profile, event);
    }

    @Test
    void onPreOpenShortageWarning_userPath_callsUserNotificationPort() {
        when(userProfilePort.findByUserId(userId)).thenReturn(Optional.of(profile));
        var event = new com.kista.tradingcore.trading.application.event.PreOpenShortageWarningEvent(
                userId, accountNickname, java.time.LocalDate.of(2026, 12, 15), java.util.List.of());

        notifier().onPreOpenShortageWarning(event);

        verify(userNotificationPort).notifyPreOpenShortage(profile, event);
    }
}
