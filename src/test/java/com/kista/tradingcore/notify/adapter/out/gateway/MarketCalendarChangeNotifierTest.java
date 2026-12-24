package com.kista.tradingcore.notify.adapter.out.gateway;

import com.kista.tradingcore.calendar.application.event.MarketCalendarChangedEvent;
import org.junit.jupiter.api.Test;

import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class MarketCalendarChangeNotifierTest {

    @Test
    void 캘린더_변경을_관리자_오류_채널로_보낸다() {
        TradingNotifyAdapter notifyAdapter = mock(TradingNotifyAdapter.class);

        new MarketCalendarChangeNotifier(notifyAdapter).onMarketCalendarChanged(new MarketCalendarChangedEvent("변경 내용"));

        verify(notifyAdapter).notifyError(argThat(e -> "변경 내용".equals(e.getMessage())));
    }
}
