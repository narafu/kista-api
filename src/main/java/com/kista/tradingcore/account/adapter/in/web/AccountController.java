package com.kista.tradingcore.account.adapter.in.web;

import com.kista.tradingcore.account.adapter.in.web.dto.AccountRequest;
import com.kista.tradingcore.account.adapter.in.web.dto.AccountResponse;
import com.kista.tradingcore.account.adapter.in.web.dto.CredentialsRequest;
import com.kista.tradingcore.account.adapter.in.web.dto.TestConnectionRequest;
import com.kista.shared.platform.page.Items;
import com.kista.tradingcore.account.application.service.AccountService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

@Tag(name = "계좌", description = "계좌 등록·조회·수정·삭제")
@RestController
@RequestMapping("/api/accounts")
@RequiredArgsConstructor
public class AccountController {

    private final AccountService accountService;
    private final Clock clock; // API 키 만료 판정 기준일(KST 오늘) — 테스트에서 Clock.fixed 주입

    // 내 계좌 목록 조회 (민감정보 마스킹)
    @Operation(summary = "내 계좌 목록 조회", description = "[전량형: 사용자의 계좌 수 — 구조적으로 작다] 로그인한 사용자의 전체 계좌 목록 반환. 계좌번호는 마지막 4자리만 노출하고 accountNo는 항상 null이다(전체 번호는 단건 조회).")
    @ApiResponse(responseCode = "200", description = "조회 성공")
    @GetMapping
    public Items<AccountResponse> list(@AuthenticationPrincipal UUID userId) {
        return Items.of(accountService.listByUser(userId).stream()
                .map(a -> AccountResponse.forList(a, LocalDate.now(clock)))
                .toList());
    }

    // 내 계좌 단건 조회 (소유권 검증, 목록과 같은 DTO + 전체 계좌번호)
    @Operation(summary = "내 계좌 단건 조회", description = "계좌 ID로 내 계좌 1건 반환. 응답 형식은 목록 항목과 같고 전체 계좌번호(accountNo)를 포함한다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "조회 성공"),
            @ApiResponse(responseCode = "403", description = "내 계좌가 아님"),
            @ApiResponse(responseCode = "404", description = "계좌를 찾을 수 없음")
    })
    @GetMapping("/{id}")
    public AccountResponse get(
            @Parameter(description = "계좌 ID", example = "a1b2c3d4-e5f6-7890-abcd-ef1234567890")
            @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId) {
        return AccountResponse.from(accountService.getOwned(id, userId), LocalDate.now(clock));
    }

    // 계좌 등록 (AES-256 암호화 저장)
    @Operation(summary = "계좌 등록", description = "증권사 계좌 및 자격증명을 AES-256 암호화하여 저장.")
    @ApiResponses({
            @ApiResponse(responseCode = "201", description = "등록 성공"),
            @ApiResponse(responseCode = "400", description = "이미 등록된 계좌이거나 잘못된 요청"),
            @ApiResponse(responseCode = "422", description = "계좌번호가 자격증명과 일치하지 않음")
    })
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public AccountResponse register(@AuthenticationPrincipal UUID userId,
                                    @Valid @RequestBody AccountRequest request) {
        // 자격증명+계좌 검증은 AccountService.register()가 증권사별로 통합 처리
        return AccountResponse.from(accountService.register(userId, request.toRegisterCommand()), LocalDate.now(clock));
    }

    // 계좌 수정 (소유권 검증)
    @Operation(summary = "계좌 수정", description = "별명을 수정. 계좌번호 및 자격증명은 수정 불가.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "수정 성공"),
            @ApiResponse(responseCode = "403", description = "내 계좌가 아님"),
            @ApiResponse(responseCode = "404", description = "계좌를 찾을 수 없음")
    })
    @PutMapping("/{id}")
    public AccountResponse update(
            @Parameter(description = "계좌 ID", example = "a1b2c3d4-e5f6-7890-abcd-ef1234567890")
            @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId,
            @RequestBody AccountRequest request) {
        return AccountResponse.from(
                accountService.update(id, userId, request.toUpdateCommand()), LocalDate.now(clock)
        );
    }

    // 계좌 API 키 교체 (소유권 검증 → 연결 테스트 통과 시 저장)
    @Operation(summary = "계좌 API 키 수정", description = "새 앱 키·시크릿으로 증권사 연결을 검증한 뒤 저장하고 키 만료일(교체 시점 + 1년 또는 입력값)을 갱신. 모의계좌는 불가.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "수정 성공"),
            @ApiResponse(responseCode = "400", description = "모의계좌이거나 다른 계좌의 키"),
            @ApiResponse(responseCode = "403", description = "내 계좌가 아님"),
            @ApiResponse(responseCode = "404", description = "계좌를 찾을 수 없음"),
            @ApiResponse(responseCode = "409", description = "다른 계좌에 이미 등록된 키"),
            @ApiResponse(responseCode = "422", description = "키가 유효하지 않거나 권한 부족")
    })
    @PutMapping("/{id}/credentials")
    public AccountResponse updateCredentials(
            @Parameter(description = "계좌 ID", example = "a1b2c3d4-e5f6-7890-abcd-ef1234567890")
            @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId,
            @Valid @RequestBody CredentialsRequest request) {
        return AccountResponse.from(accountService.updateCredentials(id, userId, request.toCommand()), LocalDate.now(clock));
    }

    // 계좌 삭제 (소유권 검증)
    @Operation(summary = "계좌 삭제", description = "미체결 주문을 증권사에 취소한 뒤 계좌와 전략·사이클·포지션을 삭제 처리(소프트 삭제). 주문 이력은 보존.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "삭제 성공"),
            @ApiResponse(responseCode = "400", description = "증권사 주문 취소에 실패한 주문이 있어 삭제 중단"),
            @ApiResponse(responseCode = "403", description = "내 계좌가 아님"),
            @ApiResponse(responseCode = "404", description = "계좌를 찾을 수 없음")
    })
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(
            @Parameter(description = "계좌 ID", example = "a1b2c3d4-e5f6-7890-abcd-ef1234567890")
            @PathVariable UUID id,
            @AuthenticationPrincipal UUID userId) {
        accountService.delete(id, userId);
    }

    // 자격증명 연결 테스트 — 실패 시 BrokerCredentialException → ProblemDetailExceptionHandler → 422
    @Operation(summary = "API 연결 테스트", description = "appKey/appSecret으로 OAuth 토큰 발급을 시도해 자격증명을 검증합니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "연결 성공"),
            @ApiResponse(responseCode = "422", description = "appKey 또는 appSecret이 유효하지 않음"),
    })
    @PostMapping("/connection-tests")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void testConnection(
            @RequestBody TestConnectionRequest request) {
        // broker 기본값은 서비스가 결정 — 실패 시 BrokerCredentialException → ProblemDetailExceptionHandler → 422
        accountService.test(request.broker(), request.appKey(), request.appSecret());
    }
}
