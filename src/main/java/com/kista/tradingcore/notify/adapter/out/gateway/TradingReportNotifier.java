package com.kista.tradingcore.notify.adapter.out.gateway;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.trading.domain.model.TradingUserProfile;
import com.kista.shared.kernel.Currency;
import com.kista.shared.contract.notify.TradeEventMessage;
import com.kista.tradingcore.trading.application.event.TradingReportReadyEvent;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.trading.domain.model.TradeLegSummary;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

// 매매 리포트 알림(Telegram/FCM)과 체결 건별 SSE 알림을 채널 라우팅과 분리 — 발행처가 트랜잭션 안이든 밖이든 fallbackExecution으로 항상 실행되게 함
@Component
@RequiredArgsConstructor
@Slf4j
class TradingReportNotifier {

    private final TradingUserNotificationAdapter userNotificationAdapter;         // 리포트 알림 발송
    private final RedisTradeEventPublisher tradeEventPublisher; // SSE 실시간 알림
    private final TradingUserProfilePort userProfilePort;                   // ID → TradingUserProfile 재조회
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    // 트랜잭션 있으면 커밋 후, 없으면 즉시 동기 실행
    @TransactionalEventListener(fallbackExecution = true)
    public void onTradingReportReady(TradingReportReadyEvent event) {
        TradingUserProfile profile = TradingUserProfiles.requireProfile(userProfilePort, event.userId());

        // TRADING_ALERT 알림 활성 여부에 따라 리포트 발송 여부 결정 (기본값 true)
        if (event.reportEnabled()) {
            userNotificationAdapter.notifyTradingReport(profile, event.accountNickname(), event.report());
            log.info("[accountId={}] 리포트 발송 완료", event.accountId());
        } else {
            log.info("[accountId={}] TRADING_ALERT 비활성 — 리포트 발송 생략", event.accountId());
        }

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
