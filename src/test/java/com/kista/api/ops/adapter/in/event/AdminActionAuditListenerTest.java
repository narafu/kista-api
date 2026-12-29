package com.kista.api.ops.adapter.in.event;

import com.kista.api.ops.adapter.out.persistence.audit.AuditLogStore;
import com.kista.api.ops.domain.model.AuditAction;
import com.kista.api.ops.application.event.AdminActionPerformedEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.Map;
import java.util.UUID;

import static org.mockito.Mockito.verify;

// ops 밖 관리자 행위 이벤트를 그대로 감사 로그 한 줄로 남긴다
@ExtendWith(MockitoExtension.class)
class AdminActionAuditListenerTest {

    @Mock AuditLogStore auditLogStore;
    @InjectMocks AdminActionAuditListener listener;

    @Test
    void 관리자_행위_이벤트를_감사로그로_남긴다() {
        UUID adminId = UUID.randomUUID();

        listener.on(new AdminActionPerformedEvent(adminId, AuditAction.SCHEDULER_TRIGGER, null, Map.of("job", "open")));

        verify(auditLogStore).log(adminId, AuditAction.SCHEDULER_TRIGGER, null, Map.of("job", "open"));
    }
}
