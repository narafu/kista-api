package com.kista.api.notify.adapter.out.gateway;

import com.kista.shared.kernel.AdminNotificationType;
import com.kista.shared.kernel.UserDeletedEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class UserDeletedNotifierTest {

    @Mock AdminNotifier adminNotifier;

    @Test
    void onUserDeleted_notifiesAdminWithUserId() {
        UserDeletedNotifier notifier = new UserDeletedNotifier(adminNotifier);
        UUID userId = UUID.randomUUID();
        UserDeletedEvent event = new UserDeletedEvent(userId);

        notifier.onUserDeleted(event);

        ArgumentCaptor<String> captor = ArgumentCaptor.forClass(String.class);
        verify(adminNotifier).notifyInfo(org.mockito.ArgumentMatchers.eq(AdminNotificationType.SYSTEM), captor.capture());
        assertThat(captor.getValue()).contains(userId.toString());
    }
}
