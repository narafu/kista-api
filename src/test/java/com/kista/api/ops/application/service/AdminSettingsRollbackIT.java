package com.kista.api.ops.application.service;

import com.kista.api.ops.adapter.out.persistence.audit.AuditLogStore;

import com.kista.api.ops.domain.model.RuntimeSettings;
import com.kista.shared.kernel.Broker;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;

import static com.kista.api.ops.domain.model.RuntimeSettingsFixtures.withApproval;
import static com.kista.api.ops.domain.model.RuntimeSettingsFixtures.withBroker;

// 설정 교체와 감사 기록은 한 트랜잭션이다 — 감사 기록이 실패하면 설정도 되돌아간다
@Tag("integration")
@SpringBootTest
@ActiveProfiles("test")
@Execution(ExecutionMode.SAME_THREAD) // 실 DB
class AdminSettingsRollbackIT {

    @Autowired AdminSettingsService service;
    @MockitoBean AuditLogStore auditLogStore;

    private RuntimeSettings before; // 시작 시점 설정

    @BeforeEach
    void setUp() {
        before = service.getSettings();
    }

    // 롤백이 깨졌을 때만 원래 설정으로 되돌린다 — 다른 IT가 뒤집힌 설정을 보지 않게 한다
    @AfterEach
    void tearDown() {
        reset(auditLogStore);
        if (!service.getSettings().equals(before)) service.updateSettings(UUID.randomUUID(), before, true);
    }

    @Test
    void 감사_기록이_실패하면_설정을_모두_되돌린다() {
        doThrow(new IllegalStateException("감사 저장 실패")).when(auditLogStore).log(any(), any(), any(), any());

        assertThatThrownBy(() -> service.updateSettings(UUID.randomUUID(), flipped(before), true)).hasMessage("감사 저장 실패");

        assertThat(service.getSettings()).isEqualTo(before);
    }

    // 승인 설정과 증권사 허용을 하나씩 뒤집은 요청
    private static RuntimeSettings flipped(RuntimeSettings before) {
        return withApproval(withBroker(before, Broker.MERITZ, !before.brokerEnabled(Broker.MERITZ)), !before.approvalRequired());
    }
}
