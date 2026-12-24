package com.kista.tradingcore.notify.adapter.out.gateway;

import com.kista.shared.kernel.AdminNotificationRequestedEvent;
import com.kista.tradingcore.trading.application.event.OrderCancelFailedEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

// OrderCancelService.cancelByCycle의 취소 실패를 관리자에게 통지 (텔레그램 HTTP 호출을 트랜잭션 밖으로 격리)
// OrderCancelService가 비-트랜잭션이므로 fallbackExecution으로 트랜잭션 없어도 즉시 동기 실행 (CycleLifecycleNotifier와 동일 패턴)
@Component
@RequiredArgsConstructor
public class OrderCancelFailureNotifier {

    private final ApplicationEventPublisher eventPublisher; // 발송 요청(api.notify가 받는다)

    // 트랜잭션 있으면 커밋 후, 없으면 즉시 동기 실행
    @TransactionalEventListener(fallbackExecution = true)
    public void onOrderCancelFailed(OrderCancelFailedEvent event) {
        eventPublisher.publishEvent(AdminNotificationRequestedEvent.error(
                "주문 취소 실패 " + event.failedCount() + "건 — strategyId=" + event.strategyId()
                        + ": " + event.summary()));
    }
}
