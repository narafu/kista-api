package com.kista.api.ops.adapter.out.persistence.audit;

import com.kista.api.ops.domain.model.AuditAction;
import com.kista.api.ops.domain.model.AuditLog;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.*;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class AuditLogPersistenceAdapterTest {

    @Mock AuditLogJpaRepository repo;
    AuditLogPersistenceAdapter adapter;

    static final UUID ADMIN_ID = UUID.randomUUID();
    static final UUID TARGET_ID = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        adapter = new AuditLogPersistenceAdapter(repo, null);
    }

    @Test
    void log_saves_entity_with_serialized_payload() {
        ArgumentCaptor<AuditLogEntity> captor = ArgumentCaptor.forClass(AuditLogEntity.class);
        when(repo.save(any(AuditLogEntity.class))).thenAnswer(inv -> inv.getArgument(0));

        adapter.log(ADMIN_ID, AuditAction.USER_DELETE, TARGET_ID, Map.of("key", "val"));

        verify(repo).save(captor.capture());
        AuditLogEntity saved = captor.getValue();
        assertThat(saved.getAdminId()).isEqualTo(ADMIN_ID);
        assertThat(saved.getAction()).isEqualTo("USER_DELETE");
        assertThat(saved.getPayload()).containsEntry("key", "val");
    }

    @Test
    void findById_returns_domain_when_found() {
        UUID entityId = UUID.randomUUID();
        AuditLogEntity entity = new AuditLogEntity(entityId, ADMIN_ID, "ACTION", "USER", TARGET_ID, null);
        when(repo.findById(entityId)).thenReturn(Optional.of(entity));

        AuditLog result = adapter.findById(entityId);

        assertThat(result.id()).isEqualTo(entityId);
        assertThat(result.adminId()).isEqualTo(ADMIN_ID);
        assertThat(result.action()).isEqualTo("ACTION");
        assertThat(result.targetType()).isEqualTo("USER");
        assertThat(result.targetId()).isEqualTo(TARGET_ID);
    }

    @Test
    void findById_throws_when_not_found() {
        UUID missingId = UUID.randomUUID();
        when(repo.findById(missingId)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> adapter.findById(missingId))
                .isInstanceOf(NoSuchElementException.class);
    }
}
