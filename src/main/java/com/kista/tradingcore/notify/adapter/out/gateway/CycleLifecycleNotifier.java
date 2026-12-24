package com.kista.tradingcore.notify.adapter.out.gateway;

import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.NotificationType;
import com.kista.shared.kernel.UserNotificationRequestedEvent;
import com.kista.shared.platform.telegram.TelegramHttpClient;
import com.kista.tradingcore.trading.application.event.CycleCompletedEvent;
import com.kista.tradingcore.trading.application.event.NewCycleStartedEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

// 사이클 종료/신규 시작 알림 — 발행처가 트랜잭션 안이든 밖이든 fallbackExecution으로 항상 실행되게 함
// 종료 발행처는 둘이고 한 종료 흐름에서 함께 발행되지 않는다 — 배치(CycleRotationService.rotate(), 트랜잭션 밖)와 관리자 수동 체결 보정(ManualTradeCorrectionService, 커밋 뒤 실행)
@Component
@RequiredArgsConstructor
class CycleLifecycleNotifier {

    private final ApplicationEventPublisher eventPublisher; // 발송 요청(api.notify가 받는다)

    @TransactionalEventListener(fallbackExecution = true)
    public void onCycleCompleted(CycleCompletedEvent event) {
        // 수동 보정은 자동 시작 정책이어도 새 사이클을 열지 않고 전략이 정지돼 있어 재개 방법을 덧붙인다
        String text = TelegramHttpClient.html("""
                🔄 <b>사이클 종료</b> — %s\n\
                %s 사이클이 완료되었습니다.\n\
                다음 사이클 정책: %s%s""",
                event.accountNickname(), TradingAlertNotifier.strategyName(event.ticker(), event.strategyType()), event.cycleRestart().label(),
                event.manualCorrection() ? "\n관리자 체결 보정으로 종료되어 새 사이클을 열지 않았고, 전략은 일시정지 상태입니다. 재개하면 새 사이클을 시작합니다(다음 사이클 투자금이 1주 가격보다 작으면 재개되지 않습니다)." : "");
        eventPublisher.publishEvent(new UserNotificationRequestedEvent(event.userId(), NotificationType.CYCLE_ALERT, "사이클 종료", text));
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onNewCycleStarted(NewCycleStartedEvent event) {
        String text = TelegramHttpClient.html("""
                🚀 <b>새 사이클 시작</b> — %s\n\
                %s 사이클이 시작되었습니다.\n\
                투자금: %s""",
                event.accountNickname(), TradingAlertNotifier.strategyName(event.ticker(), event.strategyType()), Currency.USD.display(event.initialDeposit()));
        eventPublisher.publishEvent(new UserNotificationRequestedEvent(event.userId(), NotificationType.CYCLE_ALERT, "새 사이클 시작", text));
    }
}
