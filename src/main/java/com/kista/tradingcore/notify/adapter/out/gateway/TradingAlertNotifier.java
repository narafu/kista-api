package com.kista.tradingcore.notify.adapter.out.gateway;

import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.trading.application.event.CycleRotationFailedEvent;
import com.kista.tradingcore.trading.application.event.DcaRoundSkippedEvent;
import com.kista.tradingcore.trading.application.event.InsufficientBalanceEvent;
import com.kista.tradingcore.trading.application.event.MarketCloseEvent;
import com.kista.tradingcore.trading.application.event.MarketHolidayEvent;
import com.kista.tradingcore.trading.application.event.MarketOpenEvent;
import com.kista.tradingcore.trading.application.event.PreOpenShortageWarningEvent;
import com.kista.tradingcore.trading.application.event.SeedShortageEvent;
import com.kista.tradingcore.trading.application.event.StrategyAutoPausedEvent;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import com.kista.tradingcore.trading.application.event.TradingProblemEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

// trading이 발행하는 관리자/사용자 알림 이벤트 11종을 구독해 TradingNotifyAdapter/TradingUserNotificationAdapter를 호출한다.
// trading의 발행 지점은 대부분 트랜잭션 밖이다 — phase=AFTER_COMMIT을 단독으로 쓰면 활성 트랜잭션이 없을 때 이벤트가 그냥 버려지므로 phase 미지정 + fallbackExecution=true로 트랜잭션이
// 있으면 커밋 후, 없으면 즉시 동기 실행되게 한다.
// 11개 이벤트 전부 com.kista.tradingcore.trading.application.event 소유 — AccountPort 재조회 없이 event 필드만 소비.
@Component
@RequiredArgsConstructor
public class TradingAlertNotifier {

    private final TradingNotifyAdapter notifyAdapter;                       // 관리자 알림
    private final TradingUserNotificationAdapter userNotificationAdapter;   // 사용자 알림
    private final TradingUserProfilePort userProfilePort;                   // 사용자 알림 수신자 조회

    @TransactionalEventListener(fallbackExecution = true)
    public void onTradingError(TradingErrorEvent event) {
        notifyAdapter.notifyError(new RuntimeException(event.message()));
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onTradingProblem(TradingProblemEvent event) {
        userNotificationAdapter.notifyProblem(TradingUserProfiles.requireProfile(userProfilePort, event.userId()), event.title(), event.message());
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onSeedShortage(SeedShortageEvent event) {
        notifyAdapter.notifySeedShortage(event);
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onInsufficientBalance(InsufficientBalanceEvent event) {
        userNotificationAdapter.notifyInsufficientBalance(TradingUserProfiles.requireProfile(userProfilePort, event.userId()),
                event.accountNickname(), event.strategyType(), event.ticker(), event.failedCount(), event.partiallyPlaced(), event.direction());
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onMarketHoliday(MarketHolidayEvent event) {
        notifyAdapter.notifyMarketClosed();
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onMarketOpen(MarketOpenEvent event) {
        userNotificationAdapter.notifyMarketOpen(TradingUserProfiles.requireProfile(userProfilePort, event.userId()));
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onMarketClose(MarketCloseEvent event) {
        userNotificationAdapter.notifyMarketClose(TradingUserProfiles.requireProfile(userProfilePort, event.userId()));
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onDcaRoundSkipped(DcaRoundSkippedEvent event) {
        userNotificationAdapter.notifyDcaRoundSkipped(TradingUserProfiles.requireProfile(userProfilePort, event.userId()), event);
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onPreOpenShortageWarning(PreOpenShortageWarningEvent event) {
        userNotificationAdapter.notifyPreOpenShortage(TradingUserProfiles.requireProfile(userProfilePort, event.userId()), event);
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onStrategyAutoPaused(StrategyAutoPausedEvent event) {
        userNotificationAdapter.notifyStrategyAutoPaused(TradingUserProfiles.requireProfile(userProfilePort, event.userId()),
                event.accountNickname(), event.strategyType(), event.ticker(), event.seed(), event.price(), event.raisableByReinvest());
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onCycleRotationFailed(CycleRotationFailedEvent event) {
        userNotificationAdapter.notifyCycleRotationFailed(TradingUserProfiles.requireProfile(userProfilePort, event.userId()),
                event.accountNickname(), event.strategyType(), event.ticker());
    }
}
