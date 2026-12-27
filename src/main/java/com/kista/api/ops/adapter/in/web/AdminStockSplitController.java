package com.kista.api.ops.adapter.in.web;

import com.kista.api.ops.adapter.in.web.dto.AdminSplitApplicationResponse;
import com.kista.api.ops.adapter.in.web.dto.AdminStockSplitResponse;
import com.kista.api.ops.application.service.AdminService;
import com.kista.api.ops.application.service.AdminStockSplitService;
import com.kista.api.ops.domain.model.SplitApplyRequest;
import com.kista.api.ops.domain.model.SplitCashInLieuRequest;
import com.kista.api.ops.domain.model.StockSplitConfirmRequest;
import com.kista.api.ops.domain.model.StockSplitRegisterRequest;
import com.kista.api.user.domain.model.UserSummary;
import com.kista.shared.platform.page.Items;
import com.kista.shared.platform.role.EngineEndpoint;
import com.kista.tradingcore.trading.domain.model.SplitApplicationView;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Tag(name = "Admin", description = "관리자 API")
@EngineEndpoint // 원장 쓰기와 증권사 조회가 있고 시세 보정이 worker 메모리에 있다
@RestController
@RequestMapping("/api/admin/stock-splits")
@RequiredArgsConstructor
public class AdminStockSplitController {

    private final AdminStockSplitService adminStockSplit;
    private final AdminService adminUser; // 소유자 닉네임 매핑용

    @Operation(summary = "주식분할 목록 조회", description = "[전량형: 분할은 해마다 몇 건뿐이다] 감지했거나 등록한 주식분할. 정렬: 분할일 내림차순, 종목 오름차순.")
    @GetMapping
    public Items<AdminStockSplitResponse> listStockSplits() {
        return Items.of(adminStockSplit.list().stream().map(AdminStockSplitResponse::from).toList());
    }

    @Operation(summary = "주식분할 등록", description = "감지하지 못한 분할을 직접 등록합니다. 같은 종목·분할일이 이미 있거나 분할일이 휴장일이면 400.")
    @ApiResponse(responseCode = "201", description = "등록 성공")
    @PostMapping
    public ResponseEntity<AdminStockSplitResponse> registerStockSplit(
            @AuthenticationPrincipal UUID adminId,
            @RequestBody @Valid StockSplitRegisterRequest request) {
        AdminStockSplitResponse body = AdminStockSplitResponse.from(adminStockSplit.register(adminId, request));
        return ResponseEntity.created(URI.create("/api/admin/stock-splits/" + body.id())).body(body);
    }

    @Operation(summary = "주식분할 확정", description = "분할일과 비율을 확정합니다. 해제한 분할도 확정하면 처리 대상으로 돌아옵니다. 이미 반영한 전략이 있으면 400.")
    @PatchMapping("/{id}")
    public AdminStockSplitResponse confirmStockSplit(
            @AuthenticationPrincipal UUID adminId,
            @PathVariable UUID id,
            @RequestBody @Valid StockSplitConfirmRequest request) {
        return AdminStockSplitResponse.from(adminStockSplit.confirm(adminId, id, request));
    }

    @Operation(summary = "주식분할 해제", description = "잘못 감지한 분할을 해제해 막힌 주문을 풉니다. 이미 반영한 전략이 있으면 400.")
    @PatchMapping("/{id}/dismiss")
    public AdminStockSplitResponse dismissStockSplit(@AuthenticationPrincipal UUID adminId, @PathVariable UUID id) {
        return AdminStockSplitResponse.from(adminStockSplit.dismiss(adminId, id));
    }

    @Operation(summary = "전략별 주식분할 반영 상태 조회", description = "[전량형: 한 종목의 전략 수만큼] 전략마다 지금 원장, 계산값, 증권사 보유 수량, 반영할 수 없는 이유를 줍니다. 발효 전이면 빈 목록일 수 있습니다.")
    @GetMapping("/{id}/applications")
    public Items<AdminSplitApplicationResponse> listSplitApplications(@PathVariable UUID id) {
        List<SplitApplicationView> views = adminStockSplit.applications(id);
        Map<UUID, UserSummary> userMap = UserSummaries.mapById(adminUser);
        return Items.of(views.stream().map(view -> AdminSplitApplicationResponse.from(view, userMap)).toList());
    }

    @Operation(summary = "주식분할 반영", description = "전략 하나의 원장을 환산합니다. 화면이 본 값이 최신 원장과 다르거나, 이미 반영했거나, 필요한 사유가 없으면 400이고 아무것도 바꾸지 않습니다. 응답의 brokerQuantity는 항상 null입니다.")
    @PostMapping("/{id}/applications")
    public AdminSplitApplicationResponse applyStockSplit(
            @AuthenticationPrincipal UUID adminId,
            @PathVariable UUID id,
            @RequestBody @Valid SplitApplyRequest request) {
        return toResponse(adminStockSplit.apply(adminId, id, request));
    }

    @Operation(summary = "주식분할 끝수 대금 기록", description = "1주 미만을 정산한 현금을 예수금에 한 번만 더합니다. 반영 전이거나 이미 기록했으면 400. 응답의 brokerQuantity는 항상 null입니다.")
    @PatchMapping("/{id}/applications/{strategyId}/cash-in-lieu")
    public AdminSplitApplicationResponse recordCashInLieu(
            @AuthenticationPrincipal UUID adminId,
            @PathVariable UUID id,
            @PathVariable UUID strategyId,
            @RequestBody @Valid SplitCashInLieuRequest request) {
        return toResponse(adminStockSplit.recordCashInLieu(adminId, id, strategyId, request.amount()));
    }

    private AdminSplitApplicationResponse toResponse(SplitApplicationView view) {
        return AdminSplitApplicationResponse.from(view, UserSummaries.mapById(adminUser));
    }
}
