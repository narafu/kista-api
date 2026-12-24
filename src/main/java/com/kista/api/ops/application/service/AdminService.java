package com.kista.api.ops.application.service;

import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.InstantKeyset;
import com.kista.shared.platform.time.KstDateRange;
import com.kista.shared.platform.page.PageQuery;
import com.kista.api.user.domain.model.UserSummary;
import com.kista.api.user.application.service.UserService;
import com.kista.api.user.application.port.output.UserSummaryPort;
import com.kista.api.ops.adapter.out.persistence.audit.AuditLogStore;
import com.kista.api.user.application.port.output.UserPort;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.kista.api.user.domain.model.UserRole;
import com.kista.api.user.domain.model.UserStatus;

// 관리자 사용자 관리 — 조회 + 상태/역할 변경 + 삭제 통합
@Slf4j
@Service
@RequiredArgsConstructor
@Transactional
public class AdminService {

    private final UserPort userPort;
    private final UserSummaryPort userSummaryPort;   // 관리자 화면 전용 read-model
    private final UserService userService; // 승인/거절/탈퇴 위임 (텔레그램·푸시 알림 포함)
    private final AuditLogStore auditLogStore; // 감사 로그 기록

    // 전량 — 응답 조립용 id→사용자 매핑 소비
    @Transactional(readOnly = true)
    public List<UserSummary> listAll() {
        return userSummaryPort.findAll();
    }

    // 상태·가입일(KST, 양끝 포함) 필터 keyset 페이지 — created_at DESC, id DESC. null = 필터 없음
    @Transactional(readOnly = true)
    public CursorPage<UserSummary> listPage(UserStatus status, LocalDate from, LocalDate to, PageQuery page) {
        List<UserSummary> fetched = userSummaryPort.findPage(
                status, KstDateRange.of(from, to), InstantKeyset.decode(page.cursor()), page.fetchSize());
        return CursorPage.of(fetched, page.size(), u -> InstantKeyset.encode(u.createdAt(), u.id()));
    }

    public void approveUser(UUID adminId, UUID targetUserId) {
        // UserService 위임 (텔레그램·푸시 알림 포함)
        userService.approve(targetUserId);
        log.info("관리자 사용자 승인: adminId={}, targetUserId={}", adminId, targetUserId);
        auditLogStore.log(adminId, "USER_APPROVE", "USER", targetUserId, null);
    }

    public void rejectUser(UUID adminId, UUID targetUserId) {
        // UserService 위임 (텔레그램·푸시 알림 포함)
        userService.reject(targetUserId);
        log.info("관리자 사용자 거절: adminId={}, targetUserId={}", adminId, targetUserId);
        auditLogStore.log(adminId, "USER_REJECT", "USER", targetUserId, null);
    }

    public void changeRole(UUID adminId, UUID targetUserId, UserRole role) {
        if (role == UserRole.USER) {
            // 자기 자신 강등 방지
            if (adminId.equals(targetUserId)) {
                throw new IllegalArgumentException("자기 자신의 역할을 강등할 수 없습니다.");
            }
            // 마지막 ADMIN 강등 방지 — 대상이 지금 ADMIN일 때만(이미 USER인 대상의 USER 지정은 관리자 수를 줄이지 않는다)
            if (userPort.findByIdOrThrow(targetUserId).role() == UserRole.ADMIN && userPort.countByRole(UserRole.ADMIN) <= 1) {
                throw new IllegalStateException("최소 1명의 관리자가 존재해야 합니다.");
            }
        }
        // 역할 저장 + 기존 AT 무효화는 user 모듈이 캡슐화한다
        userService.changeRole(targetUserId, role);
        log.info("관리자 역할 변경: adminId={}, targetUserId={}, role={}", adminId, targetUserId, role);
        auditLogStore.log(adminId, "USER_ROLE_CHANGE", "USER", targetUserId,
                Map.of("newRole", role.name()));
    }

    public void deleteUser(UUID adminId, UUID targetUserId) {
        userPort.findByIdOrThrow(targetUserId); // 존재 확인
        userService.deleteMe(targetUserId);
        log.info("관리자 사용자 삭제: adminId={}, targetUserId={}", adminId, targetUserId);
        auditLogStore.log(adminId, "USER_DELETE", "USER", targetUserId, null);
    }

}
