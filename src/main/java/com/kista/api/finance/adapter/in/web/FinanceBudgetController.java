package com.kista.api.finance.adapter.in.web;

import com.kista.api.finance.adapter.in.web.dto.FinanceBudgetRequest;
import com.kista.api.finance.adapter.in.web.dto.FinanceBudgetResponse;
import com.kista.api.finance.application.service.FinanceBudgetService;
import com.kista.shared.platform.page.Items;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.time.LocalDate;
import java.util.UUID;

@Tag(name = "재무")
@RestController
@RequestMapping("/api/finance/budgets")
@RequiredArgsConstructor
public class FinanceBudgetController {

    private final FinanceBudgetService financeBudgetService;

    @Operation(summary = "예산 목록 조회", description = "[전량형: 예산 규칙 수] date를 지정하면 그 날짜에 유효한 예산만 반환합니다.")
    @ApiResponse(responseCode = "200", description = "조회 성공")
    @GetMapping
    public Items<FinanceBudgetResponse> list(
            @AuthenticationPrincipal UUID userId,
            @RequestParam(required = false) UUID categoryId,
            @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return Items.of(financeBudgetService.list(userId, categoryId, date).stream()
                .map(FinanceBudgetResponse::from)
                .toList());
    }

    @Operation(summary = "예산 등록")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "등록 성공"),
            @ApiResponse(responseCode = "400", description = "잘못된 요청(검증 실패, 월 단위가 아닌 기간, 그룹 기록에 쓸 수 없는 카테고리, 소속 그룹 없음)"),
            @ApiResponse(responseCode = "403", description = "쓸 수 없는 카테고리(내 장부 것이 아님)"),
            @ApiResponse(responseCode = "404", description = "카테고리를 찾을 수 없음(삭제 포함)"),
            @ApiResponse(responseCode = "409", description = "같은 카테고리에 적용 기간이 겹치는 예산 존재")
    })
    @PostMapping
    public ResponseEntity<FinanceBudgetResponse> create(
            @AuthenticationPrincipal UUID userId,
            @Parameter(description = "true면 현재 그룹 소유로 생성")
            @RequestParam(required = false, defaultValue = "false") boolean shareToGroup,
            @Valid @RequestBody FinanceBudgetRequest request) {
        var saved = financeBudgetService.create(userId, shareToGroup, request.toCommand());
        return ResponseEntity.created(URI.create("/api/finance/budgets/" + saved.id()))
                .body(FinanceBudgetResponse.from(saved));
    }

    @Operation(summary = "예산 수정")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "수정 성공"),
            @ApiResponse(responseCode = "400", description = "잘못된 요청(검증 실패, 월 단위가 아닌 기간, 그룹 기록에 쓸 수 없는 카테고리)"),
            @ApiResponse(responseCode = "403", description = "접근 권한 없음"),
            @ApiResponse(responseCode = "404", description = "예산 또는 카테고리를 찾을 수 없음"),
            @ApiResponse(responseCode = "409", description = "같은 카테고리에 적용 기간이 겹치는 예산 존재")
    })
    @PutMapping("/{id}")
    public FinanceBudgetResponse update(
            @Parameter(description = "예산 ID") @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId,
            @Valid @RequestBody FinanceBudgetRequest request) {
        return FinanceBudgetResponse.from(financeBudgetService.update(id, userId, request.toCommand()));
    }

    @Operation(summary = "예산 그룹 공유 전환", description = "개인 소유 예산을 소유자의 현재 그룹으로 공유 전환합니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "전환 성공"),
            @ApiResponse(responseCode = "400", description = "소속 그룹 없음 또는 그룹에 쓸 수 없는 카테고리"),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아니거나 내 장부의 예산이 아님"),
            @ApiResponse(responseCode = "404", description = "예산을 찾을 수 없음"),
            @ApiResponse(responseCode = "409", description = "같은 카테고리에 적용 기간이 겹치는 그룹 예산 존재")
    })
    @PatchMapping("/{id}/share")
    public FinanceBudgetResponse share(
            @Parameter(description = "예산 ID") @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId) {
        return FinanceBudgetResponse.from(financeBudgetService.shareToGroup(id, userId));
    }

    @Operation(summary = "예산 그룹 공유 해제", description = "그룹 공유 예산을 개인 소유로 되돌립니다. 같은 그룹 멤버면 누구든 가능하지만, 입력한 사람이 그룹을 떠난 항목은 해제할 수 없습니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "해제 성공"),
            @ApiResponse(responseCode = "403", description = "접근 권한 없음"),
            @ApiResponse(responseCode = "404", description = "예산을 찾을 수 없음"),
            @ApiResponse(responseCode = "409", description = "같은 카테고리에 적용 기간이 겹치는 개인 예산 존재, 입력자가 그룹을 떠났음")
    })
    @PatchMapping("/{id}/unshare")
    public FinanceBudgetResponse unshare(
            @Parameter(description = "예산 ID") @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId) {
        return FinanceBudgetResponse.from(financeBudgetService.unshare(id, userId));
    }

    @Operation(summary = "예산 삭제", description = "파생 설정이라 하드 삭제됩니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "삭제 성공"),
            @ApiResponse(responseCode = "403", description = "접근 권한 없음"),
            @ApiResponse(responseCode = "404", description = "예산을 찾을 수 없음")
    })
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @Parameter(description = "예산 ID") @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId) {
        financeBudgetService.delete(id, userId);
    }
}
