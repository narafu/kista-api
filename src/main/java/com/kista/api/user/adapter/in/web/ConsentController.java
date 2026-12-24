package com.kista.api.user.adapter.in.web;

import com.kista.api.user.adapter.in.web.dto.ConsentRequest;
import com.kista.api.user.adapter.in.web.security.RefreshTokenCookieHelper;
import com.kista.api.user.application.service.ConsentService;
import com.kista.api.user.application.service.SignupCanceller;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@Tag(name = "약관 동의", description = "약관 동의 기록, 동의 전 가입 취소")
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class ConsentController {

    private final ConsentService consentService;
    private final SignupCanceller signupCanceller;
    private final RefreshTokenCookieHelper cookieHelper;

    @Operation(summary = "약관 동의", description = "시행 중인 약관 버전에 동의합니다. 신규는 이때 가입 신청이 끝납니다. 이미 동의한 버전이면 바뀌는 것 없이 204입니다. 처리 뒤 기존 AT는 401 TOKEN_STALE_ROLE이라 토큰을 갱신해야 합니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "동의 기록됨"),
            @ApiResponse(responseCode = "400", description = "필수 항목 누락"),
            @ApiResponse(responseCode = "409", description = "지금 동의할 버전이 아님 — code=CONSENT_VERSION_CHANGED, currentVersion에 시행 중인 버전(시행 전이면 null)")
    })
    @PutMapping("/consents/{version}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void agree(@AuthenticationPrincipal UUID userId, @PathVariable String version, @Valid @RequestBody ConsentRequest request) {
        consentService.agree(userId, version, request.items());
    }

    @Operation(summary = "가입 취소", description = "약관에 동의하지 않은 신규의 저장 정보를 바로 삭제합니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "삭제됨 — RT 쿠키도 지운다"),
            @ApiResponse(responseCode = "409", description = "가입 신청을 마친 회원이거나 남겨야 할 데이터가 있음 — code=SIGNUP_NOT_CANCELLABLE")
    })
    @DeleteMapping("/signup")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancelSignup(@AuthenticationPrincipal UUID userId, HttpServletResponse response) {
        signupCanceller.cancel(userId);
        response.addHeader(HttpHeaders.SET_COOKIE, cookieHelper.clear().toString());
    }
}
