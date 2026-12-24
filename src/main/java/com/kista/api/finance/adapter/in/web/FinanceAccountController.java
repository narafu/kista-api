package com.kista.api.finance.adapter.in.web;

import com.kista.api.finance.adapter.in.web.dto.FinanceAccountRequest;
import com.kista.api.finance.adapter.in.web.dto.FinanceAccountResponse;
import com.kista.api.finance.application.service.FinanceAccountService;
import com.kista.shared.platform.page.Items;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.net.URI;
import java.util.UUID;

@Tag(name = "재무")
@RestController
@RequestMapping("/api/finance/accounts")
@RequiredArgsConstructor
public class FinanceAccountController {

    private final FinanceAccountService financeAccountService;

    @Operation(summary = "계좌 목록 조회", description = "[전량형: 사용자 가계부 계좌 수]")
    @ApiResponse(responseCode = "200", description = "조회 성공")
    @GetMapping
    public Items<FinanceAccountResponse> list(
            @AuthenticationPrincipal UUID userId) {
        return Items.of(financeAccountService.list(userId).stream()
                .map(FinanceAccountResponse::forList)
                .toList());
    }

    @Operation(summary = "계좌 단건 조회", description = "전체 계좌번호를 포함한 계좌 1건. 그룹 공유 계좌는 수정과 같은 기준으로 현재 그룹 멤버 누구나 조회합니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "조회 성공"),
            @ApiResponse(responseCode = "403", description = "접근 권한 없음"),
            @ApiResponse(responseCode = "404", description = "계좌를 찾을 수 없음")
    })
    @GetMapping("/{id}")
    public FinanceAccountResponse get(
            @Parameter(description = "계좌 ID") @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId) {
        return FinanceAccountResponse.from(financeAccountService.get(id, userId));
    }

    @Operation(summary = "계좌 등록", description = "같은 그룹 안에서도 계좌명 중복이 허용됩니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "등록 성공"),
            @ApiResponse(responseCode = "400", description = "잘못된 요청(검증 실패, 소속 그룹 없음)"),
            @ApiResponse(responseCode = "409", description = "같은 장부에 같은 계좌번호가 있음")
    })
    @PostMapping
    public ResponseEntity<FinanceAccountResponse> create(
            @AuthenticationPrincipal UUID userId,
            @RequestParam(required = false, defaultValue = "false") boolean shareToGroup,
            @Valid @RequestBody FinanceAccountRequest request) {
        var saved = financeAccountService.create(userId, shareToGroup, request.toCommand());
        return ResponseEntity.created(URI.create("/api/finance/accounts/" + saved.id()))
                .body(FinanceAccountResponse.from(saved));
    }

    @Operation(summary = "계좌 수정")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "수정 성공"),
            @ApiResponse(responseCode = "400", description = "잘못된 요청(검증 실패)"),
            @ApiResponse(responseCode = "403", description = "접근 권한 없음"),
            @ApiResponse(responseCode = "404", description = "계좌를 찾을 수 없음"),
            @ApiResponse(responseCode = "409", description = "같은 장부에 같은 계좌번호가 있음")
    })
    @PutMapping("/{id}")
    public FinanceAccountResponse update(
            @Parameter(description = "계좌 ID") @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId,
            @Valid @RequestBody FinanceAccountRequest request) {
        return FinanceAccountResponse.from(financeAccountService.update(id, userId, request.toCommand()));
    }

    @Operation(summary = "계좌 삭제")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "삭제 성공"),
            @ApiResponse(responseCode = "403", description = "접근 권한 없음"),
            @ApiResponse(responseCode = "404", description = "계좌를 찾을 수 없음"),
            @ApiResponse(responseCode = "409", description = "내가 볼 수 있는 자산 기록이 연결돼 있음")
    })
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @Parameter(description = "계좌 ID") @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId) {
        financeAccountService.delete(id, userId);
    }

    @Operation(summary = "계좌 삭제 실행 취소", description = "삭제한 계좌를 되살립니다. 삭제와 같은 접근 검사를 거칩니다. 이미 활성이면 그대로 204입니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "복구 성공"),
            @ApiResponse(responseCode = "403", description = "접근 권한 없음"),
            @ApiResponse(responseCode = "404", description = "계좌를 찾을 수 없음"),
            @ApiResponse(responseCode = "409", description = "삭제 뒤 같은 장부에 같은 계좌번호가 새로 등록됨 또는 입력자가 탈퇴함(RESTORE_BLOCKED)")
    })
    @PostMapping("/{id}/restore")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void restore(
            @Parameter(description = "계좌 ID") @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId) {
        financeAccountService.restore(id, userId);
    }

    @Operation(summary = "계좌 그룹 공유 전환", description = "개인 소유 계좌를 소유자의 현재 그룹으로 공유 전환합니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "전환 성공"),
            @ApiResponse(responseCode = "400", description = "소속 그룹 없음"),
            @ApiResponse(responseCode = "403", description = "본인 소유가 아니거나 내 장부의 계좌가 아님"),
            @ApiResponse(responseCode = "404", description = "계좌를 찾을 수 없음"),
            @ApiResponse(responseCode = "409", description = "그룹 장부에 같은 계좌번호가 있음")
    })
    @PatchMapping("/{id}/share")
    public FinanceAccountResponse share(
            @Parameter(description = "계좌 ID") @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId) {
        return FinanceAccountResponse.from(financeAccountService.shareToGroup(id, userId));
    }

    @Operation(summary = "계좌 그룹 공유 해제", description = "그룹 공유 계좌를 개인 소유로 되돌립니다. 같은 그룹 멤버면 누구든 가능하지만, 입력한 사람이 그룹을 떠난 항목은 해제할 수 없습니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "해제 성공"),
            @ApiResponse(responseCode = "403", description = "접근 권한 없음"),
            @ApiResponse(responseCode = "404", description = "계좌를 찾을 수 없음"),
            @ApiResponse(responseCode = "409", description = "소유자 개인 장부에 같은 계좌번호가 있음, 입력자가 그룹을 떠났음")
    })
    @PatchMapping("/{id}/unshare")
    public FinanceAccountResponse unshare(
            @Parameter(description = "계좌 ID") @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId) {
        return FinanceAccountResponse.from(financeAccountService.unshare(id, userId));
    }
}
