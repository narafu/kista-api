package com.kista.api.user.adapter.in.event;

import com.kista.api.user.application.event.ApprovalRequirementDisabledEvent;
import com.kista.api.user.domain.model.UserStatus;
import com.kista.api.user.application.port.output.UserPort;
import com.kista.api.user.application.service.UserService;
import com.kista.api.user.domain.model.User;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

// 승인 설정 OFF 전환 cascade — admin이 UserService를 직접 호출하던 것을 이벤트 구독으로 전환(admin↔user 빈 순환 해소).
// AFTER_COMMIT 시점엔 원본 트랜잭션이 종료돼 있으므로 REQUIRES_NEW로 새 트랜잭션을 연다.
@Component
@RequiredArgsConstructor
class ApprovalRequirementDisabledListener {

    private final UserPort userPort;
    private final UserService userService;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onApprovalRequirementDisabled(ApprovalRequirementDisabledEvent event) {
        userPort.findAllByStatus(UserStatus.PENDING).stream()
                .map(User::id)
                .forEach(userService::approve);
    }
}
