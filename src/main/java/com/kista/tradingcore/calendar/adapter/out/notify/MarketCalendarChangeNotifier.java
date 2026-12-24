package com.kista.tradingcore.calendar.adapter.out.notify;

import com.kista.tradingcore.calendar.application.event.MarketCalendarChangedEvent;
import com.kista.shared.kernel.AdminNotificationRequestedEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

// calendar가 발행하는 휴장·개장 시각 변경을 관리자 오류 채널로 중계한다 — 저장이 롤백되면 바뀐 것이 없으므로 커밋 뒤에만 보낸다
@Component
@RequiredArgsConstructor
class MarketCalendarChangeNotifier {

    private final ApplicationEventPublisher eventPublisher; // 발송 요청(api.notify가 받는다)

    @TransactionalEventListener(fallbackExecution = true) // 다른 알림 리스너와 같은 규칙 — 트랜잭션 밖에서 발행해도 버려지지 않는다
    void onMarketCalendarChanged(MarketCalendarChangedEvent event) {
        eventPublisher.publishEvent(AdminNotificationRequestedEvent.error(event.message()));
    }
}
