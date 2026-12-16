package com.kista.api.ops.adapter.in.web;

import com.kista.api.ops.adapter.in.web.dto.AdminManualTradeCorrectionRequest;
import com.kista.shared.platform.web.DateRangeQuery;
import org.springdoc.core.annotations.ParameterObject;
import java.time.Clock;
import com.kista.api.ops.adapter.in.web.dto.AdminTradeCorrectionResponse;
import com.kista.api.ops.adapter.in.web.dto.AdminTradeResponse;
import com.kista.api.ops.domain.model.AccountSummaryResponse;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.trading.domain.model.AdminOrderFilter;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.PageQuery;
import com.kista.api.ops.domain.model.OrderResponse;
import com.kista.api.ops.domain.model.StrategySummaryResponse;
import com.kista.api.user.domain.model.UserSummary;
import com.kista.api.ops.application.service.AdminQueryService;
import com.kista.api.ops.application.service.AdminTradeCorrectionService;
import com.kista.api.ops.application.service.AdminService;
import com.kista.shared.platform.role.EngineEndpoint;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Tag(name = "Admin", description = "관리자 API")
@EngineEndpoint // 수동 체결 보정이 trading 쓰기라 같은 클래스의 조회까지 — worker
@RestController
@RequestMapping("/api/admin")
@RequiredArgsConstructor
public class AdminTradeController {

    private final AdminQueryService adminQueryService;  // 거래·계좌 조회 (기간 생략 시 전체, accountId → userId 매핑)
    private final AdminService adminUser;   // userId → nickname 매핑용
    private final AdminTradeCorrectionService adminTradeCorrection; // 관리자 수동 체결 보정
    private final Clock clock; // 기간 프리셋 환산용 KST 오늘

    // 전체 거래 내역 목록 — 일괄 조회로 N+1 방지
    @Operation(summary = "전체 거래 내역 조회", description = "[페이지형] 전체 거래 내역. 정렬: 거래일 내림차순, id 내림차순. 필터 from·to(거래일, 둘 다 포함, 둘 다 생략하면 전체)·userId·accountId·strategyId·direction·status는 전부 선택이고 서버 기본값이 없다. 기간: range(메타 dateRangePresets) 또는 from·to, 함께 쓰면 400. cursor는 이전 응답의 nextCursor(불투명 값)를 그대로 넘긴다.")
    @GetMapping("/trades")
    public CursorPage<AdminTradeResponse> listTrades(
            @ParameterObject DateRangeQuery period,
            @RequestParam(required = false) UUID userId,
            @RequestParam(required = false) UUID accountId,
            @RequestParam(required = false) UUID strategyId,
            @RequestParam(required = false) OrderDirection direction,
            @RequestParam(required = false) OrderStatus status,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer size) {
        var bounds = period.resolve(LocalDate.now(clock));
        AdminOrderFilter filter = new AdminOrderFilter(bounds.from(), bounds.to(), userId, accountId, strategyId, direction, status);
        CursorPage<OrderResponse> page = adminQueryService.listTrades(filter, PageQuery.of(cursor, size));
        // 계좌·사용자·전략 부가 정보는 페이지 행에만 일괄 조립
        return new CursorPage<>(toResponses(page.items()), page.nextCursor(), page.hasMore());
    }

    // 관리자 수동 체결 보정 — fills 배열 순서대로 여러 건을 원자적으로 반영
    @Operation(summary = "수동 체결 보정", description = "fills 배열 순서대로 여러 건을 원자적으로 반영합니다.")
    @PostMapping("/trades/manual-fills")
    public AdminTradeCorrectionResponse correctManualFills(
            @AuthenticationPrincipal UUID adminId,
            @RequestBody @Valid AdminManualTradeCorrectionRequest request) {
        return AdminTradeCorrectionResponse.from(
                adminTradeCorrection.correctManualFills(adminId, request.toCommand()));
    }

    // accountId → AccountSummaryResponse 전체 매핑 (N+1 방지용 일괄 조회)
    private Map<UUID, AccountSummaryResponse> buildAccountMap() {
        return adminQueryService.listAccounts().stream()
                .collect(Collectors.toMap(AccountSummaryResponse::id, Function.identity()));
    }

    // 주문 목록 → AdminTradeResponse 목록 변환 (accountMap/userMap/strategyTypeMap 공통 조립)
    private List<AdminTradeResponse> toResponses(List<OrderResponse> orders) {
        Map<UUID, AccountSummaryResponse> accountMap = buildAccountMap();
        Map<UUID, UserSummary> userMap = UserSummaries.mapById(adminUser);
        Set<UUID> cycleIds = orders.stream()
                .map(OrderResponse::strategyCycleId)
                .filter(Objects::nonNull)
                .collect(Collectors.toSet());
        Map<UUID, StrategySummaryResponse> strategySummaryMap = adminQueryService.getStrategySummariesByCycleIds(cycleIds);
        return orders.stream()
                .map(o -> AdminTradeResponse.from(o, accountMap, userMap, strategySummaryMap))
                .toList();
    }
}
