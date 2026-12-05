package com.kista.api.admin.adapter.in.web;

import com.kista.api.admin.adapter.in.web.dto.AdminRoleRequest;
import com.kista.api.admin.adapter.in.web.dto.AdminStatusRequest;
import com.kista.api.admin.adapter.in.web.dto.AdminUserResponse;
import com.kista.api.admin.adapter.in.web.dto.AdminAccountResponse;
import com.kista.api.admin.application.service.AdminQueryService;
import com.kista.api.admin.application.service.AdminService;
import com.kista.shared.platform.web.DateRangeQuery;
import org.springdoc.core.annotations.ParameterObject;
import java.time.Clock;
import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.Items;
import com.kista.shared.platform.page.PageQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;
import java.util.UUID;
import com.kista.api.user.domain.model.UserStatus;

@Tag(name = "Admin", description = "관리자 API")
@RestController
@RequestMapping("/api/admin/users")
@RequiredArgsConstructor
public class AdminUserController {

    private final AdminService adminUser; // 사용자 조회 + 액션 (승인/거절/역할변경/삭제)
    private final AdminQueryService adminQuery; // 사용자별 계좌 조회
    private final Clock clock; // 기간 프리셋 환산용 KST 오늘

    // 전체 또는 상태별 사용자 목록 조회
    @Operation(summary = "사용자 목록 조회", description = "[페이지형] 사용자 목록. 정렬: 가입 시각 내림차순, id 내림차순. 필터 status·from·to(가입일 KST, 둘 다 포함)는 전부 선택이고 서버 기본값이 없다(승인 대기 목록은 status=PENDING). 기간: range(메타 dateRangePresets) 또는 from·to, 함께 쓰면 400. cursor는 이전 응답의 nextCursor(불투명 값)를 그대로 넘긴다.")
    @GetMapping
    public CursorPage<AdminUserResponse> listUsers(
            @RequestParam(required = false) UserStatus status,
            @ParameterObject DateRangeQuery period,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer size) {
        var bounds = period.resolve(LocalDate.now(clock));
        return adminUser.listPage(status, bounds.from(), bounds.to(), PageQuery.of(cursor, size)).map(AdminUserResponse::from);
    }

    // 한 사용자의 계좌 — 사용자 선택 이후 계좌 드롭다운용
    @Operation(summary = "사용자 계좌 목록 조회", description = "[전량형: 한 사용자의 계좌 수 — 구조적으로 작다] 소유자 닉네임·전략 목록 포함. 정렬: 생성 시각 내림차순, id 내림차순.")
    @GetMapping("/{userId}/accounts")
    public Items<AdminAccountResponse> listUserAccounts(@PathVariable UUID userId) {
        return Items.of(AdminAccountAssembler.toResponses(adminQuery.listUserAccounts(userId), adminUser, adminQuery));
    }

    // 사용자 상태 변경 — ACTIVE(승인) / REJECTED(거절)
    @Operation(summary = "사용자 상태 변경", description = "status: ACTIVE(승인), REJECTED(거절)")
    @PatchMapping("/{userId}/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateStatus(@PathVariable UUID userId,
                             @Valid @RequestBody AdminStatusRequest body,
                             @AuthenticationPrincipal UUID adminId) {
        switch (body.status()) {
            case ACTIVE   -> adminUser.approveUser(adminId, userId);
            case REJECTED -> adminUser.rejectUser(adminId, userId, body.reason());
            default -> throw new IllegalArgumentException("허용되지 않는 status: " + body.status());
        }
    }

    // 역할 변경 (USER ↔ ADMIN)
    @Operation(summary = "역할 변경")
    @PatchMapping("/{userId}/role")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void changeRole(@PathVariable UUID userId,
                           @RequestBody AdminRoleRequest body,
                           @AuthenticationPrincipal UUID adminId) {
        adminUser.changeRole(adminId, userId, body.role());
    }

    // 사용자 삭제
    @Operation(summary = "사용자 삭제")
    @DeleteMapping("/{userId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteUser(@PathVariable UUID userId, @AuthenticationPrincipal UUID adminId) {
        adminUser.deleteUser(adminId, userId);
    }

}
