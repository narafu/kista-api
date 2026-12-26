package com.kista.tradingcore.trading.adapter.out.notify;

import com.kista.shared.kernel.AdminNotificationType;
import com.kista.shared.kernel.AdminNotificationRequestedEvent;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.trading.application.event.MarketHolidayEvent;
import com.kista.tradingcore.trading.application.event.OrderCancelFailedEvent;
import com.kista.tradingcore.trading.application.event.SeedShortageEvent;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;

import java.math.BigDecimal;
import java.util.UUID;

import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;

// 관리자 알림 — 사용자에게 가지 않고 관리자 요청 1건만 발행하는지 본다. 사용자 알림의 유형·문구는 NotificationMessageSnapshotTest가 고정한다
@ExtendWith(MockitoExtension.class)
class TradingAlertNotifierTest {

    @Mock ApplicationEventPublisher publisher;
    @InjectMocks TradingAlertNotifier notifier;

    private void assertAdminOnly(AdminNotificationRequestedEvent expected) {
        verify(publisher).publishEvent(expected);
        verifyNoMoreInteractions(publisher);
    }

    @Test
    void 매매_오류는_이스케이프하지_않은_원문을_오류로_요청한다() {
        notifier.onTradingError(new TradingErrorEvent("배치 <오류>"));
        assertAdminOnly(AdminNotificationRequestedEvent.error("배치 <오류>"));
    }

    @Test
    void 주문_취소_실패는_전략과_건수를_담아_오류로_요청한다() {
        UUID strategyId = UUID.randomUUID();
        notifier.onOrderCancelFailed(new OrderCancelFailedEvent(strategyId, 2, "orderId=a: 오류1; orderId=b: 오류2"));
        assertAdminOnly(AdminNotificationRequestedEvent.error(
                "주문 취소 실패 2건 — strategyId=" + strategyId + ": orderId=a: 오류1; orderId=b: 오류2"));
    }

    @Test
    void 휴장일은_정보로_요청한다() {
        notifier.onMarketHoliday(new MarketHolidayEvent());
        assertAdminOnly(AdminNotificationRequestedEvent.info(AdminNotificationType.SYSTEM, "오늘은 휴장일입니다. 매매를 건너뜁니다."));
    }

    @Test
    void 투자금_부족은_사이클을_시작한_경우를_알린다() {
        notifier.onSeedShortage(new SeedShortageEvent("내 <계좌>", StrategyTicker.SOXL, new BigDecimal("1234.5"), true));
        assertAdminOnly(AdminNotificationRequestedEvent.info(AdminNotificationType.ERROR,
                "투자금 부족: [내 &lt;계좌&gt;] SOXL 다음 사이클 투자금 $1,234.50 — 최소 금액보다 적어 축소된 배수로 사이클을 시작했습니다."));
    }

    @Test
    void 투자금_부족은_멈춘_경우를_구분한다() {
        notifier.onSeedShortage(new SeedShortageEvent("내 <계좌>", StrategyTicker.SOXL, new BigDecimal("12.34"), false));
        assertAdminOnly(AdminNotificationRequestedEvent.info(AdminNotificationType.ERROR,
                "투자금 부족: [내 &lt;계좌&gt;] SOXL 다음 사이클 투자금 $12.34 — 1주도 살 수 없어 새 사이클을 열지 않고 전략을 일시정지했습니다."));
    }
}
