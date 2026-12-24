package com.kista.tradingcore.notify.adapter.out.gateway;

import com.kista.shared.kernel.AdminNotificationRequestedEvent;
import com.kista.tradingcore.trading.application.event.OrderCancelFailedEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class OrderCancelFailureNotifierTest {

    @Mock ApplicationEventPublisher publisher;

    @Test
    void onOrderCancelFailed_요약을_관리자_오류로_요청한다() {
        OrderCancelFailureNotifier notifier = new OrderCancelFailureNotifier(publisher);
        UUID strategyId = UUID.randomUUID();
        OrderCancelFailedEvent event = new OrderCancelFailedEvent(strategyId, 2, "orderId=a: 오류1; orderId=b: 오류2");

        notifier.onOrderCancelFailed(event);

        ArgumentCaptor<AdminNotificationRequestedEvent> captor = ArgumentCaptor.forClass(AdminNotificationRequestedEvent.class);
        verify(publisher).publishEvent(captor.capture());
        assertThat(captor.getValue().error()).isTrue();
        assertThat(captor.getValue().message())
                .contains(strategyId.toString())
                .contains("2건")
                .contains("orderId=a: 오류1");
    }

    // OrderCancelService는 비-트랜잭션이므로 fallbackExecution=true가 아니면 이벤트가 조용히 폐기되어 알림이 유실됨
    @Test
    void onOrderCancelFailed_hasFallbackExecutionEnabled() throws NoSuchMethodException {
        TransactionalEventListener annotation = OrderCancelFailureNotifier.class
                .getDeclaredMethod("onOrderCancelFailed", OrderCancelFailedEvent.class)
                .getAnnotation(TransactionalEventListener.class);

        assertThat(annotation).isNotNull();
        assertThat(annotation.fallbackExecution()).isTrue();
    }
}
