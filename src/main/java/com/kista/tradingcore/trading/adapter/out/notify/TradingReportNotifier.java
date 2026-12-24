package com.kista.tradingcore.trading.adapter.out.notify;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.NotificationType;
import com.kista.shared.kernel.UserNotificationRequestedEvent;
import com.kista.shared.platform.telegram.TelegramHttpClient;
import com.kista.shared.contract.notify.TradeEventMessage;
import com.kista.tradingcore.trading.application.event.TradingReportReadyEvent;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.trading.domain.model.TradeLegSummary;
import com.kista.tradingcore.trading.domain.model.TradingReport;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

// 매매 리포트 알림(Telegram/FCM)과 체결 건별 SSE 알림을 보낸다 — 발행처가 트랜잭션 안이든 밖이든 fallbackExecution으로 항상 실행되게 함
@Component
@RequiredArgsConstructor
@Slf4j
class TradingReportNotifier {

    private final ApplicationEventPublisher eventPublisher; // 발송 요청(api.notify가 받는다)
    private final RedisTradeEventPublisher tradeEventPublisher; // SSE 실시간 알림
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    // 트랜잭션 있으면 커밋 후, 없으면 즉시 동기 실행
    @TransactionalEventListener(fallbackExecution = true)
    public void onTradingReportReady(TradingReportReadyEvent event) {
        // 결산 수신 여부(TRADING_ALERT)는 발송 측(api.notify)이 확인한다
        TradingReport report = event.report();
        eventPublisher.publishEvent(new UserNotificationRequestedEvent(event.userId(), NotificationType.TRADING_ALERT, "매매 결산",
                TelegramHttpClient.html("""
                        <b>매매 결산[%s]</b> — %s\n\
                        %s 매수: %s | 매도: %s""",
                        report.date(), event.accountNickname(), TradingAlertNotifier.strategyName(report.ticker(), report.strategyType()),
                        Currency.USD.display(report.totalBoughtUsd()), Currency.USD.display(report.totalSoldUsd()))));
        log.info("[accountId={}] 리포트 알림 요청 완료", event.accountId());

        // Redis 장애가 발행자(TradingReporter)로 전파되면 이미 끝난 결산이 매매 오류로 다시 알려진다 — SSE 유실은 허용한다
        try {
            publishTradeEvents(event);
            log.info("[accountId={}] SSE 매매 알림 {}건 발송 완료", event.accountId(), event.executions().size());
        } catch (RuntimeException e) {
            log.warn("[accountId={}] SSE 매매 알림 발송 실패: {}", event.accountId(), e.getMessage());
        }
    }

    // 체결 건별 SSE 실시간 알림 — 알림 설정과 무관하게 항상 발송
    private void publishTradeEvents(TradingReportReadyEvent event) {
        for (TradeLegSummary e : event.executions()) {
            TradeEventMessage tradeEvent = e.direction() == OrderDirection.SELL
                    ? TradeEventMessage.sell(e.ticker().name(), BigDecimal.valueOf(e.quantity()), e.price().doubleValue(), e.amountUsd().doubleValue(),
                            event.accountNickname(), event.accountId(), event.strategyId(), Currency.USD, Instant.now(clock))
                    : TradeEventMessage.buy(e.ticker().name(), BigDecimal.valueOf(e.quantity()), e.price().doubleValue(), e.amountUsd().doubleValue(),
                            event.accountNickname(), event.accountId(), event.strategyId(), Currency.USD, Instant.now(clock)); // 주식 체결 리포트 — USD
            tradeEventPublisher.notifyTrade(event.userId(), tradeEvent);
        }
    }
}
