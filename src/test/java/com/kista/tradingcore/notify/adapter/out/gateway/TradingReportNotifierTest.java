package com.kista.tradingcore.notify.adapter.out.gateway;

import com.kista.shared.support.FixedClockTestConfig;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.trading.domain.model.TradingUserProfile;
import com.kista.tradingcore.trading.application.event.TradingReportReadyEvent;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.trading.domain.model.TradeLegSummary;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.trading.domain.model.TradingReport;
import com.kista.shared.contract.notify.TradeEventMessage;
import org.mockito.ArgumentCaptor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import com.kista.shared.kernel.StrategyType;

@ExtendWith(MockitoExtension.class)
class TradingReportNotifierTest {

    @Mock TradingUserNotificationAdapter userNotificationAdapter;
    @Mock RedisTradeEventPublisher tradeEventPublisher;
    @Mock TradingUserProfilePort userProfilePort;

    private static final UUID USER_ID = UUID.randomUUID();
    private static final UUID ACCOUNT_ID = UUID.randomUUID();
    private static final UUID STRATEGY_ID = UUID.randomUUID();
    private static final String ACCOUNT_NICKNAME = "테스트계좌";
    private static final TradingUserProfile PROFILE = new TradingUserProfile(USER_ID, Map.of(), "token", "chat");
    private static final LocalDate TODAY = LocalDate.of(2026, 7, 30);
    private static final TradingReport REPORT = new TradingReport(
            TODAY, StrategyType.INFINITE, StrategyTicker.SOXL, new BigDecimal("100.00"), new BigDecimal("50.00"));

    private static TradeLegSummary buyLeg() {
        return new TradeLegSummary(OrderDirection.BUY, StrategyTicker.SOXL, 3, new BigDecimal("20.00"), new BigDecimal("60.00"));
    }

    private static TradeLegSummary sellLeg() {
        return new TradeLegSummary(OrderDirection.SELL, StrategyTicker.SOXL, 2, new BigDecimal("21.00"), new BigDecimal("42.00"));
    }

    @BeforeEach
    void setUp() {
        lenient().when(userProfilePort.findByUserId(USER_ID)).thenReturn(Optional.of(PROFILE));
    }

    @Test
    void reportEnabled_true이면_리포트를_발송한다() {
        TradingReportNotifier notifier = new TradingReportNotifier(userNotificationAdapter, tradeEventPublisher, userProfilePort, FixedClockTestConfig.FIXED);
        TradingReportReadyEvent event = new TradingReportReadyEvent(USER_ID, ACCOUNT_ID, STRATEGY_ID, ACCOUNT_NICKNAME, REPORT, List.of(), true);

        notifier.onTradingReportReady(event);

        verify(userNotificationAdapter).notifyTradingReport(PROFILE, ACCOUNT_NICKNAME, REPORT);
    }

    @Test
    void reportEnabled_false이면_리포트_발송을_생략한다() {
        TradingReportNotifier notifier = new TradingReportNotifier(userNotificationAdapter, tradeEventPublisher, userProfilePort, FixedClockTestConfig.FIXED);
        TradingReportReadyEvent event = new TradingReportReadyEvent(USER_ID, ACCOUNT_ID, STRATEGY_ID, ACCOUNT_NICKNAME, REPORT, List.of(), false);

        notifier.onTradingReportReady(event);

        verify(userNotificationAdapter, never()).notifyTradingReport(any(), any(), any());
    }

    @Test
    void reportEnabled_false여도_SSE_알림은_항상_발송된다() {
        TradingReportNotifier notifier = new TradingReportNotifier(userNotificationAdapter, tradeEventPublisher, userProfilePort, FixedClockTestConfig.FIXED);
        TradingReportReadyEvent event = new TradingReportReadyEvent(
                USER_ID, ACCOUNT_ID, STRATEGY_ID, ACCOUNT_NICKNAME, REPORT, List.of(buyLeg(), sellLeg()), false);

        notifier.onTradingReportReady(event);

        verify(userNotificationAdapter, never()).notifyTradingReport(any(), any(), any());
        verify(tradeEventPublisher, times(2)).notifyTrade(eq(PROFILE.userId()), any());
    }

    @Test
    void BUY_체결_건별로_SSE_알림을_발송한다() {
        TradingReportNotifier notifier = new TradingReportNotifier(userNotificationAdapter, tradeEventPublisher, userProfilePort, FixedClockTestConfig.FIXED);
        TradeLegSummary buy = buyLeg();
        TradingReportReadyEvent event = new TradingReportReadyEvent(USER_ID, ACCOUNT_ID, STRATEGY_ID, ACCOUNT_NICKNAME, REPORT, List.of(buy), true);

        notifier.onTradingReportReady(event);

        // SSE payload에 계좌·전략 ID가 실려 UI가 해당 키만 무효화할 수 있다
        ArgumentCaptor<TradeEventMessage> captor = ArgumentCaptor.forClass(TradeEventMessage.class);
        verify(tradeEventPublisher, times(1)).notifyTrade(eq(PROFILE.userId()), captor.capture());
        assertThat(captor.getValue().accountId()).isEqualTo(ACCOUNT_ID);
        assertThat(captor.getValue().strategyId()).isEqualTo(STRATEGY_ID);
        assertThat(captor.getValue().currency()).isEqualTo(com.kista.shared.kernel.Currency.USD);
    }

    @Test
    void SELL_체결_건별로_SSE_알림을_발송한다() {
        TradingReportNotifier notifier = new TradingReportNotifier(userNotificationAdapter, tradeEventPublisher, userProfilePort, FixedClockTestConfig.FIXED);
        TradeLegSummary sell = sellLeg();
        TradingReportReadyEvent event = new TradingReportReadyEvent(USER_ID, ACCOUNT_ID, STRATEGY_ID, ACCOUNT_NICKNAME, REPORT, List.of(sell), true);

        notifier.onTradingReportReady(event);

        verify(tradeEventPublisher, times(1)).notifyTrade(eq(PROFILE.userId()), any());
    }

    @Test
    void BUY와_SELL이_섞이면_체결건수만큼_SSE_알림이_발송된다() {
        TradingReportNotifier notifier = new TradingReportNotifier(userNotificationAdapter, tradeEventPublisher, userProfilePort, FixedClockTestConfig.FIXED);
        TradingReportReadyEvent event = new TradingReportReadyEvent(
                USER_ID, ACCOUNT_ID, STRATEGY_ID, ACCOUNT_NICKNAME, REPORT, List.of(buyLeg(), sellLeg()), true);

        notifier.onTradingReportReady(event);

        verify(tradeEventPublisher, times(2)).notifyTrade(eq(PROFILE.userId()), any());
    }

    @Test
    void SSE_발행이_실패해도_결산은_한_번만_보내고_발행자에게_예외를_던지지_않는다() {
        TradingReportNotifier notifier = new TradingReportNotifier(userNotificationAdapter, tradeEventPublisher, userProfilePort, FixedClockTestConfig.FIXED);
        doThrow(new IllegalStateException("Redis 연결 실패")).when(tradeEventPublisher).notifyTrade(any(), any());
        TradingReportReadyEvent event = new TradingReportReadyEvent(USER_ID, ACCOUNT_ID, STRATEGY_ID, ACCOUNT_NICKNAME, REPORT, List.of(buyLeg()), true);

        assertThatCode(() -> notifier.onTradingReportReady(event)).doesNotThrowAnyException();

        verify(userNotificationAdapter, times(1)).notifyTradingReport(PROFILE, ACCOUNT_NICKNAME, REPORT);
    }
}
