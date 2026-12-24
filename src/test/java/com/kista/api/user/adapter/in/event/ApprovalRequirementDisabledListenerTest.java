package com.kista.api.user.adapter.in.event;

import com.kista.api.user.application.event.ApprovalRequirementDisabledEvent;
import com.kista.api.user.application.port.output.ApprovalPolicyPort;
import com.kista.api.user.application.port.output.UserPort;
import com.kista.api.user.application.service.UserService;
import com.kista.api.user.domain.model.User;
import com.kista.api.user.domain.model.UserStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.UUID;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ApprovalRequirementDisabledListenerTest {

    @Mock UserPort userPort;
    @Mock UserService userService;
    @Mock ApprovalPolicyPort approvalPolicyPort;
    @InjectMocks ApprovalRequirementDisabledListener listener;

    @Test
    void 승인_설정이_꺼져_있으면_대기자를_모두_승인한다() {
        UUID userId = UUID.randomUUID();
        User pending = mock(User.class);
        when(pending.id()).thenReturn(userId);
        when(userPort.findAllByStatus(UserStatus.PENDING)).thenReturn(List.of(pending));

        listener.onApprovalRequirementDisabled(new ApprovalRequirementDisabledEvent());

        verify(userService).approve(userId);
    }

    // 실패한 이벤트가 재발행되기 전에 관리자가 승인 설정을 다시 켠 경우
    @Test
    void 재시도_시점에_승인_설정이_다시_켜졌으면_승인하지_않는다() {
        when(approvalPolicyPort.approvalRequiredForUpdate()).thenReturn(true);

        listener.onApprovalRequirementDisabled(new ApprovalRequirementDisabledEvent());

        verifyNoInteractions(userPort, userService);
    }

    @Test
    void 동의_전_신규는_일괄_승인에서_뺀다() {
        User newcomer = mock(User.class);
        when(newcomer.signupPending()).thenReturn(true);
        when(userPort.findAllByStatus(UserStatus.PENDING)).thenReturn(List.of(newcomer));

        listener.onApprovalRequirementDisabled(new ApprovalRequirementDisabledEvent());

        verifyNoInteractions(userService);
    }
}
