package com.kista.api.ops.application.service;

import com.kista.api.ops.adapter.out.persistence.audit.AuditLogStore;
import com.kista.api.user.domain.model.UserSummary;
import com.kista.api.user.application.service.UserService;
import com.kista.api.user.application.port.output.UserSummaryPort;
import com.kista.api.user.application.port.output.UserPort;
import com.kista.api.support.DomainFixtures;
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

    @Mock UserPort userPort;
    @Mock UserSummaryPort userSummaryPort;
    @Mock UserService userService;
    @Mock AuditLogStore auditLogStore;

    @InjectMocks AdminService adminService;

    @Test
    void approveUser_delegatesAndLogsAudit() {
        UUID adminId = UUID.randomUUID(), targetId = UUID.randomUUID();

        adminService.approveUser(adminId, targetId);

        verify(userService).approve(targetId);
        verify(auditLogStore).log(eq(adminId), eq("USER_APPROVE"), eq("USER"), eq(targetId), any());
    }

    @Test
    void rejectUser_delegatesAndLogsAudit() {
        UUID adminId = UUID.randomUUID(), targetId = UUID.randomUUID();

        adminService.rejectUser(adminId, targetId);

        verify(userService).reject(targetId);
        verify(auditLogStore).log(eq(adminId), eq("USER_REJECT"), eq("USER"), eq(targetId), isNull());
    }

    @Test
    void changeRole_delegatesToUserUseCaseAndLogsAudit() {
        UUID adminId = UUID.randomUUID(), targetId = UUID.randomUUID();

        adminService.changeRole(adminId, targetId, UserRole.ADMIN);

        // 역할 저장 + AT 무효화는 user 모듈(UserService.changeRole)이 담당 — admin은 검증과 감사 로그만
        verify(userService).changeRole(targetId, UserRole.ADMIN);
        verify(auditLogStore).log(eq(adminId), eq("USER_ROLE_CHANGE"), eq("USER"), eq(targetId), any());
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
    void changeRole_throwsWhenLastAdmin() {
        UUID adminId = UUID.randomUUID(), targetId = UUID.randomUUID();
        when(userPort.findByIdOrThrow(targetId)).thenReturn(DomainFixtures.userWithStatus(targetId, UserStatus.ACTIVE, UserRole.ADMIN));
        when(userPort.countByRole(UserRole.ADMIN)).thenReturn(1L);

        assertThatThrownBy(() -> adminService.changeRole(adminId, targetId, UserRole.USER))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("최소 1명");
        verify(userService, never()).changeRole(any(), any());
    }

    @Test
    void changeRole_allowsDemotionWhenMultipleAdmins() {
        UUID adminId = UUID.randomUUID(), targetId = UUID.randomUUID();
        when(userPort.findByIdOrThrow(targetId)).thenReturn(DomainFixtures.userWithStatus(targetId, UserStatus.ACTIVE, UserRole.ADMIN));
        when(userPort.countByRole(UserRole.ADMIN)).thenReturn(2L);

        adminService.changeRole(adminId, targetId, UserRole.USER);

        verify(userService).changeRole(targetId, UserRole.USER);
    }

    @Test
    void changeRole_toUserForNonAdminTarget_skipsLastAdminCheck() {
        // 대상이 이미 USER면 관리자 수가 줄지 않으므로 마지막 관리자 검사로 막지 않는다
        UUID adminId = UUID.randomUUID(), targetId = UUID.randomUUID();
        when(userPort.findByIdOrThrow(targetId)).thenReturn(DomainFixtures.userWithStatus(targetId, UserStatus.ACTIVE, UserRole.USER));

        adminService.changeRole(adminId, targetId, UserRole.USER);

        verify(userPort, never()).countByRole(any());
        verify(userService).changeRole(targetId, UserRole.USER);
    }

    @Test
    void deleteUser_softDeletesCascadeAndLogsAudit() {
        UUID adminId = UUID.randomUUID(), targetId = UUID.randomUUID();
        when(userPort.findByIdOrThrow(targetId)).thenReturn(DomainFixtures.userWithStatus(targetId, UserStatus.ACTIVE));

        adminService.deleteUser(adminId, targetId);

        // cascade 삭제는 UserService.deleteMe로 위임
        verify(userService).deleteMe(targetId);
        verify(auditLogStore).log(eq(adminId), eq("USER_DELETE"), eq("USER"), eq(targetId), any());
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
