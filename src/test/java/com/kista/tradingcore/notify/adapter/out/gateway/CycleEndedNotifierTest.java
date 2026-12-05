package com.kista.tradingcore.notify.adapter.out.gateway;

import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.trading.domain.model.TradingUserProfile;
import com.kista.tradingcore.notify.application.port.output.TradingUserNotificationPort;
import com.kista.tradingcore.trading.application.event.CycleEndedEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.trading.domain.model.StrategyCycleSeedType;

@ExtendWith(MockitoExtension.class)
class CycleEndedNotifierTest {

    @Mock TradingUserNotificationPort userNotificationPort;
    @Mock TradingUserProfilePort userProfilePort;

    @Test
    void onCycleEnded_notifiesUserOfCycleCompletion() {
        CycleEndedNotifier notifier = new CycleEndedNotifier(userNotificationPort, userProfilePort);
        UUID userId = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        TradingUserProfile profile = new TradingUserProfile(userId, Map.of(), "token", "chat");
        when(userProfilePort.findByUserId(userId)).thenReturn(Optional.of(profile));
        CycleEndedEvent event = new CycleEndedEvent(userId, accountId, "테스트계좌",
                StrategyType.PRIVACY, StrategyTicker.SOXL, StrategyCycleSeedType.NONE);

        notifier.onCycleEnded(event);

        verify(userNotificationPort).notifyCycleCompleted(profile, "테스트계좌",
                StrategyType.PRIVACY, StrategyTicker.SOXL, StrategyCycleSeedType.NONE);
    }

    // profile 미존재(탈퇴 soft-delete) 시 예외 없이 채널 없는 프로필로 넘기는지 검증
    @Test
    void onCycleEnded_usesChannelLessProfileWhenProfileMissing() {
        CycleEndedNotifier notifier = new CycleEndedNotifier(userNotificationPort, userProfilePort);
        UUID userId = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        when(userProfilePort.findByUserId(userId)).thenReturn(Optional.empty());
        CycleEndedEvent event = new CycleEndedEvent(userId, accountId, "테스트계좌",
                StrategyType.PRIVACY, StrategyTicker.SOXL, StrategyCycleSeedType.NONE);

        notifier.onCycleEnded(event);

        verify(userNotificationPort).notifyCycleCompleted(new TradingUserProfile(userId, Map.of(), null, null), "테스트계좌",
                StrategyType.PRIVACY, StrategyTicker.SOXL, StrategyCycleSeedType.NONE);
    }
}
