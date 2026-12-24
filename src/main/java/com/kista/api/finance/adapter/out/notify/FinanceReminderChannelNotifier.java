package com.kista.api.finance.adapter.out.notify;

import com.kista.api.finance.application.event.FinanceRegistrationReminderDueEvent;
import com.kista.shared.kernel.NotificationType;
import com.kista.shared.kernel.UserNotificationRequestedEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

// finance가 발행하는 가계부 등록 리마인더 이벤트를 알림 유형·문구로 바꿔 발송을 요청한다(발송은 api.notify).
// 발행 지점이 트랜잭션 밖 스케쥴러라 @TransactionalEventListener가 아닌 동기 @EventListener로 받는다.
@Component
@RequiredArgsConstructor
class FinanceReminderChannelNotifier {

    private final ApplicationEventPublisher eventPublisher; // 발송 요청

    @EventListener
    public void onReminderDue(FinanceRegistrationReminderDueEvent event) {
        eventPublisher.publishEvent(new UserNotificationRequestedEvent(
                event.userId(), NotificationType.FINANCE_REMINDER, event.title(), event.body()));
    }
}
