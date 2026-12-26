package com.kista.api.notify.adapter.out.gateway;

import com.kista.shared.kernel.AdminNotificationType;
import com.kista.shared.kernel.UserDeletedEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

// UserCascadeDeleter의 cascade 삭제 완료를 트랜잭션 커밋 후 관리자에게 통지 (삭제 작업 완료 이력용)
@Component
@RequiredArgsConstructor
public class UserDeletedNotifier {

    private final AdminNotifier adminNotifier; // 관리자 알림

    @TransactionalEventListener(fallbackExecution = true)
    public void onUserDeleted(UserDeletedEvent event) {
        adminNotifier.notifyInfo(AdminNotificationType.SYSTEM, "[userId=" + event.userId() + "] 사용자 cascade 삭제 완료");
    }
}
