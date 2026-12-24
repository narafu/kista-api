package com.kista.api.finance.adapter.out.notify;

import com.kista.api.finance.application.event.FinanceRegistrationReminderDueEvent;
import com.kista.shared.kernel.NotificationType;
import com.kista.shared.kernel.UserNotificationRequestedEvent;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;

import java.util.UUID;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class FinanceReminderChannelNotifierTest {

    @Test
    void 리마인더_이벤트를_FINANCE_REMINDER_유형으로_발송_요청한다() {
        ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
        UUID userId = UUID.randomUUID();

        new FinanceReminderChannelNotifier(publisher).onReminderDue(new FinanceRegistrationReminderDueEvent(userId, "제목", "📒 본문"));

        verify(publisher).publishEvent(new UserNotificationRequestedEvent(userId, NotificationType.FINANCE_REMINDER, "제목", "📒 본문"));
    }
}
