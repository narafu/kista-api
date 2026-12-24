package com.kista.tradingcore.notify.adapter.out.gateway;

import com.kista.tradingcore.calendar.application.event.MarketCalendarChangedEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

// calendar가 발행하는 휴장·개장 시각 변경을 관리자 오류 채널로 중계한다 — 저장이 롤백되면 바뀐 것이 없으므로 커밋 뒤에만 보낸다
@Component
@RequiredArgsConstructor
class MarketCalendarChangeNotifier {

    private final TradingNotifyAdapter notifyAdapter; // 관리자 알림 발송

    @TransactionalEventListener(fallbackExecution = true) // 다른 알림 리스너와 같은 규칙 — 트랜잭션 밖에서 발행해도 버려지지 않는다
    void onMarketCalendarChanged(MarketCalendarChangedEvent event) {
        notifyAdapter.notifyError(new RuntimeException(event.message()));
    }
}
