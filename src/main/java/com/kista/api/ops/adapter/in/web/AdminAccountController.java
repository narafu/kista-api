package com.kista.api.ops.adapter.in.web;

import com.kista.api.ops.adapter.in.web.dto.AdminAccountResponse;
import com.kista.shared.platform.web.DateRangeQuery;
import org.springdoc.core.annotations.ParameterObject;
import java.time.Clock;
import com.kista.api.ops.adapter.in.web.dto.AdminStrategyResponse;
import com.kista.api.ops.adapter.in.web.dto.StrategyStatusRequest;
import com.kista.api.ops.domain.model.AccountSummaryResponse;
import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.Items;
import com.kista.shared.platform.page.PageQuery;
import com.kista.api.user.domain.model.UserSummary;
import com.kista.api.ops.domain.model.StrategyResponse;
import com.kista.api.ops.application.service.AdminAccountLedgerService;
import com.kista.api.ops.application.service.AdminQueryService;
import com.kista.api.ops.application.service.AdminStrategyService;
import com.kista.api.ops.application.service.AdminService;
import com.kista.shared.platform.role.EngineEndpoint;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Tag(name = "Admin", description = "관리자 API")
@EngineEndpoint // 전략 상태 변경이 trading 쓰기·broker에 닿는다 — worker
@RestController
@RequestMapping("/api/admin/accounts")
@RequiredArgsConstructor
public class AdminAccountController {

    private final AdminQueryService adminQueryService;  // 계좌 목록 조회
    private final AdminAccountLedgerService adminAccountLedger; // 계좌 목록의 전략·원장 일괄 조회
    private final AdminService adminUser;    // ownerNickname 조회용 사용자 목록
    private final AdminStrategyService adminStrategy; // 관리자 전략 상태 변경
    private final Clock clock; // 기간 프리셋 환산용 KST 오늘

    @Operation(summary = "계좌 목록 조회", description = "[페이지형] 소유자 닉네임과 전략 목록, 원장 금액(계좌 예수금·평가금 합, 전략별 보유수량·평단가·예수금·평가금)을 포함한 계좌 목록. 평가금은 공용 시세 기준이며 시세 조회 실패면 null. 정렬: 생성 시각 내림차순, id 내림차순. 필터 from·to(생성일 KST, 둘 다 포함)·userId·broker·strategyType(해당 종류의 전략 보유 — 상태 무관, 삭제 제외)은 전부 선택이고 서버 기본값이 없다. 기간: range(메타 dateRangePresets) 또는 from·to, 함께 쓰면 400. cursor는 이전 응답의 nextCursor(불투명 값)를 그대로 넘긴다.")
    @GetMapping
    public CursorPage<AdminAccountResponse> listAccounts(
            @ParameterObject DateRangeQuery period,
            @RequestParam(required = false) UUID userId,
            @RequestParam(required = false) Broker broker,
            @RequestParam(required = false) StrategyType strategyType,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer size) {
        var bounds = period.resolve(LocalDate.now(clock));
        CursorPage<AccountSummaryResponse> page = adminQueryService.listAccountPage(
                userId, broker, strategyType, bounds.from(), bounds.to(), PageQuery.of(cursor, size));
        return new CursorPage<>(AdminAccountAssembler.toResponsesWithLedger(page.items(), adminUser, adminAccountLedger),
                page.nextCursor(), page.hasMore());
    }

    // 계좌 선택 이후 전략 선택 드롭다운용 목록
    @Operation(summary = "계좌 전략 목록 조회", description = "[전량형: 계좌당 종목 유니크라 전략 수가 구조적으로 작다] 계좌 선택 이후 전략 선택 드롭다운용 목록.")
    @GetMapping("/{accountId}/strategies")
    public Items<AdminStrategyResponse> listStrategies(@PathVariable UUID accountId) {
        return Items.of(adminQueryService.listStrategies(accountId).stream()
                .map(AdminStrategyResponse::from)
                .toList());
    }

    @Operation(summary = "전략 상태 변경", description = "status: ACTIVE(재개), PAUSED(일시중지)")
    @PatchMapping("/{accountId}/strategies/{strategyId}/status")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void updateStrategyStatus(
            @PathVariable UUID accountId,
            @PathVariable UUID strategyId,
            @Valid @RequestBody StrategyStatusRequest body,
            @AuthenticationPrincipal UUID adminId) {
        switch (body.status()) {
            case ACTIVE -> adminStrategy.resumeStrategy(adminId, accountId, strategyId);
            case PAUSED -> adminStrategy.pauseStrategy(adminId, accountId, strategyId);
            default -> throw new IllegalArgumentException("허용되지 않는 상태입니다.");
        }
    }

}
