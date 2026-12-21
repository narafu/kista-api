package com.kista.api.ops.adapter.in.web;

import com.kista.api.ops.adapter.in.web.dto.AdminAccountItem;
import com.kista.shared.platform.web.DateRangeQuery;
import org.springdoc.core.annotations.ParameterObject;
import java.time.Clock;
import com.kista.api.ops.adapter.in.web.dto.AnomaliesResponse;
import com.kista.api.ops.adapter.in.web.dto.AuditLogResponse;
import com.kista.api.ops.adapter.in.web.dto.ErrorLogResponse;
import com.kista.api.ops.domain.model.AdminAnomalies;
import com.kista.api.user.domain.model.UserSummary;
import com.kista.api.ops.application.service.AdminQueryService;
import com.kista.api.ops.application.service.AdminService;
import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.PageQuery;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;


import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Tag(name = "Admin", description = "관리자 API")
@RestController
@RequestMapping("/api/admin/logs")
@RequiredArgsConstructor
public class AdminObservabilityController {

    private final AdminQueryService adminQueryService;
    private final AdminService adminUser;
    private final Clock clock; // 기간 프리셋 환산용 KST 오늘

    // 감사 로그 — 관리자 액션 기록
    @Operation(summary = "감사 로그 조회", description = "[페이지형] 관리자 액션 기록. 정렬: 기록 시각 내림차순, id 내림차순. 필터 from·to(기록일 KST, 둘 다 포함)는 선택이고 생략하면 전체. 기간: range(메타 dateRangePresets) 또는 from·to, 함께 쓰면 400. cursor는 이전 응답의 nextCursor(불투명 값)를 그대로 넘긴다.")
    @GetMapping("/audit")
    public CursorPage<AuditLogResponse> listAuditLogs(
            @ParameterObject DateRangeQuery period,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer size) {
        var bounds = period.resolve(LocalDate.now(clock));
        return adminQueryService.listAuditLogs(bounds.from(), bounds.to(), PageQuery.of(cursor, size)).map(AuditLogResponse::from);
    }

    // 오류 로그 — 서버 예외 기록
    @Operation(summary = "오류 로그 조회", description = "[페이지형] 미처리 서버 예외 기록. 정렬: 기록 시각 내림차순, id 내림차순. 필터 from·to(기록일 KST, 둘 다 포함)는 선택이고 생략하면 전체. 기간: range(메타 dateRangePresets) 또는 from·to, 함께 쓰면 400. cursor는 이전 응답의 nextCursor(불투명 값)를 그대로 넘긴다.")
    @GetMapping("/errors")
    public CursorPage<ErrorLogResponse> listErrorLogs(
            @ParameterObject DateRangeQuery period,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer size) {
        var bounds = period.resolve(LocalDate.now(clock));
        return adminQueryService.listErrorLogs(bounds.from(), bounds.to(), PageQuery.of(cursor, size)).map(ErrorLogResponse::from);
    }

    // 오류 로그 소프트 삭제 — 조치 완료 처리
    @Operation(summary = "오류 로그 소프트 삭제", description = "조치 완료 처리를 위해 오류 로그를 소프트 삭제합니다.")
    @DeleteMapping("/errors/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void softDeleteErrorLog(@AuthenticationPrincipal UUID adminId, @PathVariable UUID id) {
        adminQueryService.resolveErrorLog(adminId, id);
    }

    // 이상 징후 — 일시중지·비활성 계좌
    @Operation(summary = "이상 징후 조회", description = "일시중지·비활성 계좌 목록을 반환합니다. 기간: range(메타 dateRangePresets) 또는 from·to, 함께 쓰면 400.")
    @GetMapping("/anomalies")
    public AnomaliesResponse getAnomalies(
            @RequestParam(defaultValue = "7") int inactiveDays,
            @ParameterObject DateRangeQuery period) {
        var bounds = period.resolve(LocalDate.now(clock));
        AdminAnomalies anomalies = adminQueryService.getAnomalies(inactiveDays, bounds.from(), bounds.to());
        Map<UUID, UserSummary> userMap = UserSummaries.mapById(adminUser);

        List<AdminAccountItem> paused = anomalies.pausedAccounts().stream()
                .map(a -> AdminAccountItem.from(a, userMap))
                .toList();
        List<AdminAccountItem> inactive = anomalies.inactiveAccounts().stream()
                .map(a -> AdminAccountItem.from(a, userMap))
                .toList();

        return new AnomaliesResponse(paused, inactive);
    }

}
