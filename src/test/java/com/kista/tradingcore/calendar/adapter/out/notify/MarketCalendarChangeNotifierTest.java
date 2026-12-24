package com.kista.tradingcore.calendar.adapter.out.notify;

import com.kista.tradingcore.calendar.application.event.MarketCalendarChangedEvent;
import com.kista.shared.kernel.AdminNotificationRequestedEvent;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class MarketCalendarChangeNotifierTest {

    @Test
    void 캘린더_변경을_관리자_오류_채널로_보낸다() {
        ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);

        new MarketCalendarChangeNotifier(eventPublisher).onMarketCalendarChanged(new MarketCalendarChangedEvent("변경 내용"));

        verify(eventPublisher).publishEvent(AdminNotificationRequestedEvent.error("변경 내용"));
    }
}
