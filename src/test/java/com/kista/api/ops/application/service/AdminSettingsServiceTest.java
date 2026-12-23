package com.kista.api.ops.application.service;

import com.kista.api.ops.application.port.output.AuditLogPort;
import com.kista.api.ops.domain.model.AuditAction;
import com.kista.api.ops.domain.model.RuntimeSettings;
import com.kista.shared.kernel.Broker;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import static com.kista.api.ops.domain.model.RuntimeSettingsFixtures.withApproval;
import static com.kista.api.ops.domain.model.RuntimeSettingsFixtures.withBroker;

class AdminSettingsServiceTest {

    private final AuditLogPort auditLogPort = mock(AuditLogPort.class); // 감사 로그 대역
    private final RuntimeSettingsService runtimeSettingsService = mock(RuntimeSettingsService.class); // 설정 트랜잭션 경계 대역
    private final AdminSettingsService service = new AdminSettingsService(runtimeSettingsService, auditLogPort);

    @Test
    void updateSettings_logsOnlyChangedFlags() {
        UUID adminId = UUID.randomUUID();
        RuntimeSettings previous = RuntimeSettings.defaults();
        RuntimeSettings requested = withApproval(withBroker(previous, Broker.TOSS, false), false);
        when(runtimeSettingsService.update(requested, true))
                .thenReturn(new RuntimeSettingsService.Updated(previous, requested));

        assertThat(service.updateSettings(adminId, requested, true)).isEqualTo(requested);

        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
        verify(auditLogPort).log(eq(adminId), eq(AuditAction.RUNTIME_SETTINGS_UPDATE), isNull(), payload.capture());
        assertThat(payload.getValue()).containsOnly(
                Map.entry("approvalRequired", false), Map.entry("brokers", Map.of("TOSS", false)));
    }
}
