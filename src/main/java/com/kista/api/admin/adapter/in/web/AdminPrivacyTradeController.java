package com.kista.api.admin.adapter.in.web;

import com.kista.api.admin.domain.model.PrivacyBaseCreateResult;
import com.kista.api.admin.adapter.in.web.dto.AdminPrivacyBaseResponse;
import com.kista.api.admin.application.service.AdminPrivacyTradeService;
import com.kista.api.admin.application.service.AdminQueryService;
import com.kista.shared.platform.web.DateRangeQuery;
import org.springdoc.core.annotations.ParameterObject;
import java.time.Clock;
import com.kista.shared.contract.privacy.FidaOrderRequest;
import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.Items;
import com.kista.shared.platform.page.PageQuery;
import com.kista.api.admin.domain.model.PrivacyBaseUpdateRequest;
import com.kista.api.admin.domain.model.PrivacyOrderAddRequest;
import com.kista.api.admin.domain.model.PrivacyOrderUpdateRequest;
import com.kista.shared.platform.role.EngineEndpoint;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;
import java.time.LocalDate;
import java.util.UUID;

@Tag(name = "Admin", description = "관리자 API")
@EngineEndpoint // trading_ref 기준 매매표 쓰기 — 엔진(worker) 경로
@RestController
@RequestMapping("/api/admin/privacy-trade-bases")
@RequiredArgsConstructor
public class AdminPrivacyTradeController {

    private final AdminQueryService adminQueryService;
    private final AdminPrivacyTradeService adminPrivacyTrade;
    private final Clock clock; // 기간 프리셋 환산용 KST 오늘

    // PRIVACY 기준 매매표(master) + 주문 명세(detail) keyset 페이지
    @Operation(summary = "PRIVACY 기준 매매표 목록 조회", description = "[페이지형] 기준 매매표(master)와 주문 명세(detail). 정렬: 발행일 내림차순, id 내림차순. 기간: range(메타 dateRangePresets) 또는 from·to(발행일, 둘 다 포함), 함께 쓰면 400. sinceYearlyReset(종목별 최근 연초 재설정일 이후)도 기간과 함께 쓰면 400이고, 모두 생략하면 전체입니다. cycleBoundary·yearlyReset은 필터와 무관하게 종목 전체 이력 기준입니다. cursor는 이전 응답의 nextCursor(불투명 값)를 그대로 넘깁니다.")
    @GetMapping
    public CursorPage<AdminPrivacyBaseResponse> listBases(
            @ParameterObject DateRangeQuery period,
            @RequestParam(defaultValue = "false") boolean sinceYearlyReset,
            @RequestParam(required = false) String cursor,
            @RequestParam(required = false) Integer size) {
        // range는 resolve 후 from으로 바뀌어 ALL이 사라지므로 sinceYearlyReset 혼용은 여기서 먼저 막는다
        if (period.range() != null && sinceYearlyReset) {
            throw new IllegalArgumentException("sinceYearlyReset와 기간(range·from·to)은 함께 지정할 수 없습니다.");
        }
        var bounds = period.resolve(LocalDate.now(clock));
        return adminQueryService.listPrivacyBases(bounds.from(), bounds.to(), sinceYearlyReset, PageQuery.of(cursor, size))
                .map(AdminPrivacyBaseResponse::from);
    }

    // 차트 시계열 — 종목 이력 누적(누적 실현손익 등)이 필요해 페이지 없이 전량
    @Operation(summary = "PRIVACY 기준 매매표 차트 시계열 조회", description = "[전량형: 차트 시계열 — 최근 5년 상한] 최근 5년 기준 매매표 전량. 정렬: 발행일 내림차순, id 내림차순. cycleBoundary·yearlyReset은 종목 전체 이력 기준입니다.")
    @GetMapping("/series")
    public Items<AdminPrivacyBaseResponse> listSeries() {
        return Items.of(adminQueryService.listPrivacyBaseSeries().stream().map(AdminPrivacyBaseResponse::from).toList());
    }

    // FIDA 오류 대응 수동 등록 — executeFidaOrder와 동일 멱등 규칙(동일 내용 200, 다른 내용 409)
    @Operation(summary = "PRIVACY 기준 매매표 수동 등록", description = "FIDA 수신 실패 등 오류 대응용. 동일 (releaseDate, ticker) 존재 시 내용이 같으면 200(멱등), 다르면 409.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "신규 등록 성공"),
            @ApiResponse(responseCode = "200", description = "기존 동일 데이터 존재 — 멱등 처리"),
            @ApiResponse(responseCode = "409", description = "같은 날짜/종목에 내용이 다른 데이터 존재")
    })
    @PostMapping
    public ResponseEntity<AdminPrivacyBaseResponse> createBase(
            @AuthenticationPrincipal UUID adminId,
            @RequestBody @Valid FidaOrderRequest command) {
        PrivacyBaseCreateResult result = adminPrivacyTrade.createBase(adminId, command);
        AdminPrivacyBaseResponse body = AdminPrivacyBaseResponse.from(result.view());
        if (!result.created()) return ResponseEntity.ok(body);
        return ResponseEntity.created(URI.create("/api/admin/privacy-trade-bases/" + result.view().id())).body(body);
    }

    // 마스터 필드(기준가·실현손익·평단가·보유수량) 전체 교체
    @Operation(summary = "PRIVACY 기준 매매표 마스터 수정")
    @PatchMapping("/{id}")
    public AdminPrivacyBaseResponse updateBase(
            @AuthenticationPrincipal UUID adminId,
            @PathVariable UUID id,
            @RequestBody @Valid PrivacyBaseUpdateRequest command) {
        return AdminPrivacyBaseResponse.from(adminPrivacyTrade.updateBase(adminId, id, command));
    }

    // 개별 주문 명세 가격·수량 수정
    @Operation(summary = "PRIVACY 주문 명세 수정")
    @PatchMapping("/{baseId}/orders/{orderId}")
    public AdminPrivacyBaseResponse updateOrder(
            @AuthenticationPrincipal UUID adminId,
            @PathVariable UUID baseId,
            @PathVariable UUID orderId,
            @RequestBody @Valid PrivacyOrderUpdateRequest command) {
        return AdminPrivacyBaseResponse.from(adminPrivacyTrade.updateOrder(adminId, baseId, orderId, command));
    }

    // 주문 명세 추가
    @Operation(summary = "PRIVACY 주문 명세 추가")
    @PostMapping("/{baseId}/orders")
    public AdminPrivacyBaseResponse addOrder(
            @AuthenticationPrincipal UUID adminId,
            @PathVariable UUID baseId,
            @RequestBody @Valid PrivacyOrderAddRequest command) {
        return AdminPrivacyBaseResponse.from(adminPrivacyTrade.addOrder(adminId, baseId, command));
    }

    // 주문 명세 삭제 — 마지막 1건은 삭제 불가(400)
    @Operation(summary = "PRIVACY 주문 명세 삭제")
    @DeleteMapping("/{baseId}/orders/{orderId}")
    public AdminPrivacyBaseResponse deleteOrder(
            @AuthenticationPrincipal UUID adminId,
            @PathVariable UUID baseId,
            @PathVariable UUID orderId) {
        return AdminPrivacyBaseResponse.from(adminPrivacyTrade.deleteOrder(adminId, baseId, orderId));
    }

}
