package com.kista.api.ops.application.service;

import com.kista.api.ops.adapter.out.persistence.audit.AuditLogStore;
import com.kista.api.user.domain.model.UserSummary;
import com.kista.api.user.application.service.UserService;
import com.kista.api.user.application.port.output.UserSummaryPort;
import com.kista.api.ops.adapter.out.persistence.audit.AuditLogStore;
import com.kista.api.ops.domain.model.AuditAction;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import com.kista.api.user.domain.model.UserRole;
import com.kista.api.user.domain.model.UserStatus;

@ExtendWith(MockitoExtension.class)
class AdminServiceTest {

    @Mock UserSummaryPort userSummaryPort;
    @Mock UserService userService;
    @Mock AuditLogStore auditLogStore;

    @InjectMocks AdminService adminService;

    @Test
    void approveUser_delegatesAndLogsAudit() {
        UUID adminId = UUID.randomUUID(), targetId = UUID.randomUUID();

        adminService.approveUser(adminId, targetId);

        verify(userService).approve(targetId);
        verify(auditLogStore).log(eq(adminId), eq(AuditAction.USER_APPROVE), eq(targetId), any());
    }

    @Test
    void rejectUser_delegatesAndLogsAudit() {
        UUID adminId = UUID.randomUUID(), targetId = UUID.randomUUID();

        adminService.rejectUser(adminId, targetId);

        verify(userService).reject(targetId);
        verify(auditLogStore).log(eq(adminId), eq(AuditAction.USER_REJECT), eq(targetId), isNull());
    }

    @Test
    void changeRole_delegatesToUserUseCaseAndLogsAudit() {
        UUID adminId = UUID.randomUUID(), targetId = UUID.randomUUID();
        when(userService.changeRole(targetId, UserRole.ADMIN)).thenReturn(true);

        adminService.changeRole(adminId, targetId, UserRole.ADMIN);

        // 역할 저장·마지막 관리자 검증·AT 무효화는 user 모듈(UserService.changeRole)이 담당 — admin은 본인 강등 방지와 감사 로그만
        verify(userService).changeRole(targetId, UserRole.ADMIN);
        verify(auditLogStore).log(eq(adminId), eq(AuditAction.USER_ROLE_CHANGE), eq(targetId), any());
    }

    @Test
    void changeRole_sameRole_skipsAudit() {
        UUID adminId = UUID.randomUUID(), targetId = UUID.randomUUID();
        when(userService.changeRole(targetId, UserRole.USER)).thenReturn(false);

        adminService.changeRole(adminId, targetId, UserRole.USER);

        verify(auditLogStore, never()).log(any(), any(), any(), any());
    }

    @Test
    void changeRole_throwsWhenSelfDemotion() {
        UUID adminId = UUID.randomUUID();

        assertThatThrownBy(() -> adminService.changeRole(adminId, adminId, UserRole.USER))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("자기 자신");
        verify(userService, never()).changeRole(any(), any());
    }

    @Test
    void changeRole_lastAdminRejectionFromUserModule_skipsAudit() {
        UUID adminId = UUID.randomUUID(), targetId = UUID.randomUUID();
        when(userService.changeRole(targetId, UserRole.USER)).thenThrow(new IllegalStateException("최소 1명의 관리자가 존재해야 합니다."));

        assertThatThrownBy(() -> adminService.changeRole(adminId, targetId, UserRole.USER))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("최소 1명");
        verify(auditLogStore, never()).log(any(), any(), any(), any());
    }

    @Test
    void deleteUser_softDeletesCascadeAndLogsAudit() {
        UUID adminId = UUID.randomUUID(), targetId = UUID.randomUUID();

        adminService.deleteUser(adminId, targetId);

        // cascade 삭제와 마지막 관리자 검증은 UserService.deleteMe로 위임
        verify(userService).deleteMe(targetId);
        verify(auditLogStore).log(eq(adminId), eq(AuditAction.USER_DELETE), eq(targetId), any());
    }

    @Test
    void deleteUser_self_throwsWithoutDeleting() {
        UUID adminId = UUID.randomUUID();

        assertThatThrownBy(() -> adminService.deleteUser(adminId, adminId))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("본인 계정");
        verify(userService, never()).deleteMe(any());
        verify(auditLogStore, never()).log(any(), any(), any(), any());
    }

    @Test
    void listPage_가입일을_KST_구간으로_바꾸고_size_더_읽어_nextCursor를_만든다() {
        Instant t = Instant.parse("2026-07-02T00:00:00.123456Z");
        UserSummary u1 = new UserSummary(UUID.randomUUID(), "a", UserStatus.PENDING, UserRole.USER, t);
        UserSummary u2 = new UserSummary(UUID.randomUUID(), "b", UserStatus.PENDING, UserRole.USER, t.minusSeconds(5));
        when(userSummaryPort.findPage(eq(UserStatus.PENDING),
                eq(new com.kista.shared.platform.time.KstDateRange(Instant.parse("2026-06-30T15:00:00Z"), Instant.parse("2026-07-01T15:00:00Z"))),
                eq(null), eq(2))).thenReturn(List.of(u1, u2));

        var page = adminService.listPage(UserStatus.PENDING, java.time.LocalDate.of(2026, 7, 1), java.time.LocalDate.of(2026, 7, 1),
                com.kista.shared.platform.page.PageQuery.of(null, 1));

        assertThat(page.items()).containsExactly(u1);
        assertThat(page.hasMore()).isTrue();
        assertThat(com.kista.shared.platform.page.InstantKeyset.decode(page.nextCursor()))
                .isEqualTo(new com.kista.shared.platform.page.InstantKeyset(t, u1.id()));
    }
}
