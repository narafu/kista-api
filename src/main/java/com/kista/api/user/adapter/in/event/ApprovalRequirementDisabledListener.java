package com.kista.api.user.adapter.in.event;

import com.kista.api.user.application.event.ApprovalRequirementDisabledEvent;
import com.kista.api.user.domain.model.UserStatus;
import com.kista.api.user.application.port.output.ApprovalPolicyPort;
import com.kista.api.user.application.port.output.UserPort;
import com.kista.api.user.application.service.UserService;
import com.kista.api.user.domain.model.User;
import com.kista.shared.platform.event.DurableEventListener;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

// 승인 설정 OFF 전환 cascade — admin이 UserService를 직접 호출하던 것을 이벤트 구독으로 전환(admin↔user 빈 순환 해소).
// AFTER_COMMIT 시점엔 원본 트랜잭션이 종료돼 있으므로 REQUIRES_NEW로 새 트랜잭션을 연다.
@Component
@RequiredArgsConstructor
class ApprovalRequirementDisabledListener {

    private final UserPort userPort;
    private final UserService userService;
    private final ApprovalPolicyPort approvalPolicyPort; // 재시도 시점의 승인 설정 확인

    @DurableEventListener
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onApprovalRequirementDisabled(ApprovalRequirementDisabledEvent event) {
        // 실패분은 나중에 재발행된다 — 그 사이 승인 설정을 다시 켰으면 새 신청자까지 승인하지 않는다(잠금 조회로 설정 전환과 직렬화)
        if (approvalPolicyPort.approvalRequiredForUpdate()) return;
        userPort.findAllByStatus(UserStatus.PENDING).stream()
                .filter(user -> !user.signupPending()) // 동의 전 신규는 가입 신청이 끝나지 않았다 — 동의할 때 승인 설정을 본다
                .map(User::id)
                .forEach(userService::approve);
    }
}
