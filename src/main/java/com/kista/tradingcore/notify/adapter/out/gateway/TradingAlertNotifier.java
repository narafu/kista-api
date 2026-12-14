package com.kista.tradingcore.notify.adapter.out.gateway;

import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.trading.domain.model.TradingUserProfile;
import com.kista.tradingcore.trading.application.event.BatchInterruptedEvent;
import com.kista.tradingcore.trading.application.event.CycleRotationFailedEvent;
import com.kista.tradingcore.trading.application.event.DcaRoundSkippedEvent;
import com.kista.tradingcore.trading.application.event.InsufficientBalanceEvent;
import com.kista.tradingcore.trading.application.event.MarketClosedEvent;
import com.kista.tradingcore.trading.application.event.MarketCloseEvent;
import com.kista.tradingcore.trading.application.event.MarketOpenEvent;
import com.kista.tradingcore.trading.application.event.PreOpenShortageWarningEvent;
import com.kista.tradingcore.trading.application.event.StrategyAutoPausedEvent;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

// trading이 발행하는 관리자/사용자 알림 이벤트 10종을 구독해 TradingNotifyAdapter/TradingUserNotificationAdapter를 호출한다.
// trading의 발행 지점 어느 하나도 클래스/메서드에 @Transactional이 없음을 확인했다 — phase=AFTER_COMMIT을
// 단독으로 쓰면 활성 트랜잭션이 없을 때 이벤트가 그냥 버려지므로 phase 미지정 + fallbackExecution=true로 트랜잭션이
// 있으면 커밋 후, 없으면 즉시 동기 실행되게 한다.
// 10개 이벤트 전부 com.kista.tradingcore.trading.application.event 소유 — AccountPort 재조회 없이 event 필드만 소비.
@Component
@RequiredArgsConstructor
public class TradingAlertNotifier {

    private final TradingNotifyAdapter notifyAdapter;                       // 관리자 알림
    private final TradingUserNotificationAdapter userNotificationAdapter;   // 사용자 알림
    private final TradingUserProfilePort userProfilePort;                   // onMarketOpen/onMarketClose/onBatchInterrupted용

    @TransactionalEventListener(fallbackExecution = true)
    public void onTradingError(TradingErrorEvent event) {
        if (event.userId() == null) {
            notifyAdapter.notifyError(new RuntimeException(event.message()));
        } else {
            TradingUserProfile profile = TradingUserProfiles.requireProfile(userProfilePort, event.userId());
            userNotificationAdapter.notifyError(profile, new RuntimeException(event.message()));
        }
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onInsufficientBalance(InsufficientBalanceEvent event) {
        if (event.userId() == null) {
            notifyAdapter.notifyInsufficientBalance(event.holdings(), event.deposit(), event.ticker());
        } else {
            TradingUserProfile profile = TradingUserProfiles.requireProfile(userProfilePort, event.userId());
            userNotificationAdapter.notifyInsufficientBalance(profile, event.accountNickname(), event.strategyType(), event.ticker(),
                    event.failedCount(), event.partiallyPlaced(), event.directionOrBuy());
        }
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onMarketClosed(MarketClosedEvent event) {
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
    public void onBatchInterrupted(BatchInterruptedEvent event) {
        userNotificationAdapter.notifyBatchInterrupted(
                TradingUserProfiles.requireProfile(userProfilePort, event.userId()), event.accountNickname());
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onStrategyAutoPaused(StrategyAutoPausedEvent event) {
        userNotificationAdapter.notifyStrategyAutoPaused(TradingUserProfiles.requireProfile(userProfilePort, event.userId()),
                event.accountNickname(), event.strategyType(), event.ticker(), event.seed(), event.price());
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onCycleRotationFailed(CycleRotationFailedEvent event) {
        userNotificationAdapter.notifyCycleRotationFailed(TradingUserProfiles.requireProfile(userProfilePort, event.userId()),
                event.accountNickname(), event.strategyType(), event.ticker());
    }
}
