package com.kista.tradingcore.notify.adapter.out.gateway;

import com.kista.tradingcore.trading.application.event.SeedShortageEvent;
import com.kista.tradingcore.trading.application.event.TradingProblemEvent;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.trading.domain.model.TradingUserProfile;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.trading.application.event.InsufficientBalanceEvent;
import com.kista.tradingcore.trading.application.event.MarketCloseEvent;
import com.kista.tradingcore.trading.application.event.MarketHolidayEvent;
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

import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.kista.shared.kernel.StrategyType;

// trading이 발행하는 관리자/사용자 알림 이벤트가 TradingNotifyAdapter/TradingUserNotificationAdapter로 정확히 라우팅되는지 검증
@ExtendWith(MockitoExtension.class)
class TradingAlertNotifierTest {

    @Mock TradingNotifyAdapter notifyAdapter;
    @Mock TradingUserNotificationAdapter userNotificationAdapter;
    @Mock TradingUserProfilePort userProfilePort;

    private final UUID userId = UUID.randomUUID();
    private final UUID accountId = UUID.randomUUID();
    private final String accountNickname = "테스트계좌";
    private final TradingUserProfile profile = new TradingUserProfile(userId, Map.of(), "token", "chat");

    private TradingAlertNotifier notifier() {
        return new TradingAlertNotifier(notifyAdapter, userNotificationAdapter, userProfilePort);
    }

    @Test
    void onTradingError_관리자에게만_보낸다() {
        notifier().onTradingError(new TradingErrorEvent("배치 오류"));

        verify(notifyAdapter).notifyError(argThat(e -> "배치 오류".equals(e.getMessage())));
        verifyNoInteractions(userNotificationAdapter);
    }

    @Test
    void onTradingProblem_사용자에게만_보낸다() {
        when(userProfilePort.findByUserId(userId)).thenReturn(Optional.of(profile));

        notifier().onTradingProblem(new TradingProblemEvent(userId, "주문 건너뜀", "사유"));

        verify(userNotificationAdapter).notifyProblem(profile, "주문 건너뜀", "사유");
        verifyNoInteractions(notifyAdapter);
    }

    @Test
    void onSeedShortage_관리자에게만_보낸다() {
        var event = new SeedShortageEvent(accountNickname, StrategyTicker.SOXL, new BigDecimal("100.00"), true);

        notifier().onSeedShortage(event);

        verify(notifyAdapter).notifySeedShortage(event);
        verifyNoInteractions(userNotificationAdapter);
    }

    @Test
    void onInsufficientBalance_userPath_callsUserNotificationPortWithStrategyType() {
        when(userProfilePort.findByUserId(userId)).thenReturn(Optional.of(profile));

        notifier().onInsufficientBalance(
                new InsufficientBalanceEvent(userId, accountId, accountNickname, StrategyTicker.SOXL, StrategyType.INFINITE, 0, false, OrderDirection.BUY));

        verify(userNotificationAdapter).notifyInsufficientBalance(profile, accountNickname, StrategyType.INFINITE, StrategyTicker.SOXL, 0, false, OrderDirection.BUY);
        verifyNoInteractions(notifyAdapter);
    }

    @Test
    void onInsufficientBalance_userPath_forwardsFailedCountAndPartialFlag() {
        when(userProfilePort.findByUserId(userId)).thenReturn(Optional.of(profile));

        notifier().onInsufficientBalance(
                new InsufficientBalanceEvent(userId, accountId, accountNickname, StrategyTicker.SOXL, StrategyType.INFINITE, 2, true, OrderDirection.BUY));

        verify(userNotificationAdapter).notifyInsufficientBalance(profile, accountNickname, StrategyType.INFINITE, StrategyTicker.SOXL, 2, true, OrderDirection.BUY);
    }

    @Test
    void onInsufficientBalance_userPath_forwardsSellDirection() {
        when(userProfilePort.findByUserId(userId)).thenReturn(Optional.of(profile));

        notifier().onInsufficientBalance(
                new InsufficientBalanceEvent(userId, accountId, accountNickname, StrategyTicker.SOXL, StrategyType.INFINITE, 1, false, OrderDirection.SELL));

        verify(userNotificationAdapter).notifyInsufficientBalance(profile, accountNickname, StrategyType.INFINITE, StrategyTicker.SOXL, 1, false, OrderDirection.SELL);
    }

    @Test
    void onStrategyAutoPaused_notifies_user_only() {
        when(userProfilePort.findByUserId(userId)).thenReturn(Optional.of(profile));
        BigDecimal seed = new BigDecimal("12.34");
        BigDecimal price = new BigDecimal("60.00");

        notifier().onStrategyAutoPaused(new StrategyAutoPausedEvent(
                userId, accountId, "메인", StrategyType.INFINITE, StrategyTicker.SOXL, seed, price, true));

        verify(userNotificationAdapter).notifyStrategyAutoPaused(profile, "메인", StrategyType.INFINITE, StrategyTicker.SOXL, seed, price, true);
        verifyNoInteractions(notifyAdapter);
    }

    @Test
    void onCycleRotationFailed_notifies_user_only() {
        when(userProfilePort.findByUserId(userId)).thenReturn(Optional.of(profile));

        notifier().onCycleRotationFailed(new com.kista.tradingcore.trading.application.event.CycleRotationFailedEvent(
                userId, accountId, "메인", StrategyType.INFINITE, StrategyTicker.SOXL));

        verify(userNotificationAdapter).notifyCycleRotationFailed(profile, "메인", StrategyType.INFINITE, StrategyTicker.SOXL);
        verifyNoInteractions(notifyAdapter);
    }

    @Test
    void onMarketHoliday_callsNotifyPort() {
        notifier().onMarketHoliday(new MarketHolidayEvent());

        verify(notifyAdapter).notifyMarketClosed();
    }

    @Test
    void onMarketOpen_callsUserNotificationPort() {
        when(userProfilePort.findByUserId(userId)).thenReturn(Optional.of(profile));

        notifier().onMarketOpen(new MarketOpenEvent(userId));

        verify(userNotificationAdapter).notifyMarketOpen(profile);
    }

    @Test
    void onMarketClose_callsUserNotificationPort() {
        when(userProfilePort.findByUserId(userId)).thenReturn(Optional.of(profile));

        notifier().onMarketClose(new MarketCloseEvent(userId));

        verify(userNotificationAdapter).notifyMarketClose(profile);
    }

    @Test
    void onDcaRoundSkipped_userPath_callsUserNotificationPort() {
        when(userProfilePort.findByUserId(userId)).thenReturn(Optional.of(profile));
        var event = new com.kista.tradingcore.trading.application.event.DcaRoundSkippedEvent(
                userId, accountNickname, StrategyTicker.UPRO,
                2, com.kista.shared.kernel.OrderDirection.BUY, java.time.LocalDate.of(2026, 10, 14),
                com.kista.shared.kernel.DcaSkipReason.BELOW_ONE_SHARE, "x");

        notifier().onDcaRoundSkipped(event);

        verify(userNotificationAdapter).notifyDcaRoundSkipped(profile, event);
    }

    @Test
    void onPreOpenShortageWarning_userPath_callsUserNotificationPort() {
        when(userProfilePort.findByUserId(userId)).thenReturn(Optional.of(profile));
        var event = new com.kista.tradingcore.trading.application.event.PreOpenShortageWarningEvent(
                userId, accountNickname, java.time.LocalDate.of(2026, 12, 15), java.util.List.of());

        notifier().onPreOpenShortageWarning(event);

        verify(userNotificationAdapter).notifyPreOpenShortage(profile, event);
    }
}
