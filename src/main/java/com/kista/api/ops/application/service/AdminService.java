package com.kista.api.ops.application.service;

import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.InstantKeyset;
import com.kista.shared.platform.time.KstDateRange;
import com.kista.shared.platform.page.PageQuery;
import com.kista.api.user.domain.model.UserSummary;
import com.kista.api.user.application.service.UserService;
import com.kista.api.user.application.port.output.UserSummaryPort;
import com.kista.api.ops.adapter.out.persistence.audit.AuditLogStore;
import com.kista.api.ops.domain.model.AuditAction;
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
        auditLogStore.log(adminId, AuditAction.USER_APPROVE, targetUserId, null);
    }

    public void rejectUser(UUID adminId, UUID targetUserId) {
        // UserService 위임 (텔레그램·푸시 알림 포함)
        userService.reject(targetUserId);
        log.info("관리자 사용자 거절: adminId={}, targetUserId={}", adminId, targetUserId);
        auditLogStore.log(adminId, AuditAction.USER_REJECT, targetUserId, null);
    }

    public void changeRole(UUID adminId, UUID targetUserId, UserRole role) {
        // 자기 자신 강등 방지 — 마지막 관리자·ACTIVE 승격 검증과 역할 저장·AT 무효화는 user 모듈이 캡슐화한다
        if (role == UserRole.USER && adminId.equals(targetUserId)) {
            throw new IllegalArgumentException("자기 자신의 역할을 강등할 수 없습니다.");
        }
        if (!userService.changeRole(targetUserId, role)) return; // 이미 그 역할 — 바뀐 게 없으니 감사 기록도 남기지 않는다
        log.info("관리자 역할 변경: adminId={}, targetUserId={}, role={}", adminId, targetUserId, role);
        auditLogStore.log(adminId, AuditAction.USER_ROLE_CHANGE, targetUserId,
                Map.of("newRole", role.name()));
    }

    public void deleteUser(UUID adminId, UUID targetUserId) {
        // 본인 계정은 관리자 화면에서 지우지 않는다(탈퇴 메뉴 경로) — 마지막 관리자 검증은 user 모듈 deleteMe가 한다
        if (adminId.equals(targetUserId)) {
            throw new IllegalArgumentException("본인 계정은 관리자 화면에서 삭제할 수 없습니다.");
        }
        userService.deleteMe(targetUserId);
        log.info("관리자 사용자 삭제: adminId={}, targetUserId={}", adminId, targetUserId);
        auditLogStore.log(adminId, AuditAction.USER_DELETE, targetUserId, null);
    }

}
