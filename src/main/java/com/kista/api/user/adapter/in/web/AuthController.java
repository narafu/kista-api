package com.kista.api.user.adapter.in.web;

import com.kista.api.user.adapter.in.web.dto.KakaoCallbackRequest;
import com.kista.api.user.adapter.in.web.dto.KakaoLoginResponse;
import com.kista.api.user.adapter.in.web.dto.RefreshResponse;
import com.kista.api.user.adapter.in.web.dto.UserResponse;
import com.kista.api.user.adapter.in.web.security.JwtIssuerService;
import com.kista.api.user.adapter.in.web.security.RefreshTokenCookieHelper;
import com.kista.api.user.domain.model.ConsentRequirement;
import com.kista.api.user.domain.model.User;
import com.kista.api.user.domain.model.UserSettings;
import com.kista.api.user.application.service.UserSettingsService;
import com.kista.api.user.application.service.AdminNotificationSettingsService;
import com.kista.api.user.application.service.ConsentService;
import com.kista.api.user.application.service.TokenService;
import com.kista.api.user.application.service.UserService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.util.UUID;

@Tag(name = "인증", description = "카카오 OAuth 로그인, 토큰 갱신, 사용자 정보 조회, 승인 신청")
@RestController
@RequestMapping("/api/auth")
@RequiredArgsConstructor
public class AuthController {

    private final UserService userService;
    private final TokenService tokenService;
    private final JwtIssuerService jwtIssuerService;
    private final JwtDecoder jwtDecoder; // AT 파싱용 — logout 시 jti 추출
    private final RefreshTokenCookieHelper cookieHelper;
    private final UserSettingsService userSettingsService; // UserResponse 알림 설정·추천 목록 조회용
    private final AdminNotificationSettingsService adminNotificationSettingsService; // UserResponse의 pushEnabled
    private final ConsentService consentService; // AT 클레임·UserResponse의 동의 필요 여부


    // 카카오 OAuth 인가 코드로 로그인 — AT(body) + RT(HttpOnly 쿠키) 발급
    @Operation(summary = "카카오 로그인", description = "카카오 OAuth 인가 코드로 로그인. 신규 사용자는 PENDING 상태로 가입 후 관리자 승인 대기. 약관 시행 중이면 user.consent에 동의해야 가입 신청이 끝난다.")
    @ApiResponse(responseCode = "200", description = "로그인 성공 (JWT 반환)")
    @PostMapping("/kakao/callback")
    @SecurityRequirements
    public KakaoLoginResponse kakaoCallback(@RequestBody KakaoCallbackRequest request,
                                             HttpServletRequest httpRequest,
                                             HttpServletResponse httpResponse) {
        User user = userService.login(request.code(), request.redirectUri());
        ConsentRequirement consent = consentService.requirementFor(user);
        String rawRt = tokenService.issueRefreshToken(user.id(), httpRequest.getHeader("User-Agent"),
                cookieHelper.extract(httpRequest));
        httpResponse.addHeader(HttpHeaders.SET_COOKIE, cookieHelper.issue(rawRt).toString());
        String at = jwtIssuerService.issue(user.id(), user.role(), user.status(), consent);
        UserSettings settings = userSettingsService.getByUserId(user.id());
        return new KakaoLoginResponse(at, "bearer", jwtIssuerService.expiresInSeconds(), UserResponse.from(user, settings, userService.reapplyAvailableAt(user), consent,
                adminNotificationSettingsService.pushEnabled(user)));
    }

    // RT 쿠키로 새 AT + RT 발급 (RTR)
    @Operation(summary = "토큰 갱신", description = "HttpOnly 쿠키의 refresh_token으로 새 AT + RT를 발급합니다.")
    @ApiResponses({
            @ApiResponse(responseCode = "200", description = "갱신 성공"),
            @ApiResponse(responseCode = "401", description = "유효하지 않은 refresh token")
    })
    @PostMapping("/refresh")
    @SecurityRequirements
    public RefreshResponse refresh(HttpServletRequest request, HttpServletResponse response) {
        String rawRt = cookieHelper.extract(request);
        if (rawRt == null) {
            response.setStatus(HttpServletResponse.SC_UNAUTHORIZED);
            return null;
        }
        var result = tokenService.refresh(rawRt, request.getHeader("User-Agent"));
        response.addHeader(HttpHeaders.SET_COOKIE, cookieHelper.issue(result.newRawRefreshToken(), result.refreshTokenRemaining()).toString());
        String newAt = jwtIssuerService.issue(result.userId(), result.userRole(), result.userStatus(), result.consent());
        return new RefreshResponse(newAt, "bearer", jwtIssuerService.expiresInSeconds());
    }

    // 로그아웃 — RT 삭제 + AT jti 블랙리스트 + 쿠키 삭제
    @Operation(summary = "로그아웃", description = "refresh_token 쿠키를 무효화하고 AT jti를 즉시 차단합니다.")
    @ApiResponse(responseCode = "204", description = "로그아웃 성공")
    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @SecurityRequirements
    public void logout(HttpServletRequest request, HttpServletResponse response) {
        String rawRt = cookieHelper.extract(request);
        String jti = null;
        Instant atExpiresAt = null;
        UUID atUserId = null;
        // AT가 있으면 파싱하여 jti + exp + 사용자 추출 — 실패하면 RT 삭제만 한다
        String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authHeader != null && authHeader.startsWith("Bearer ")) {
            try {
                Jwt jwt = jwtDecoder.decode(authHeader.substring(7));
                jti = jwt.getId();           // jti 클레임
                atExpiresAt = jwt.getExpiresAt(); // exp 클레임
                atUserId = UUID.fromString(jwt.getSubject()); // sub 클레임
            } catch (Exception _) {
                // AT 파싱 실패는 무시 — RT 삭제만으로도 로그아웃 효과
            }
        }
        // RT 쿠키가 없어도 호출한다 — 제시된 AT의 jti는 차단해야 한다
        tokenService.logout(rawRt, jti, atExpiresAt, atUserId);
        response.addHeader(HttpHeaders.SET_COOKIE, cookieHelper.clear().toString());
    }

    // 현재 사용자 정보 및 상태 조회
    @Operation(summary = "내 정보 조회", description = "현재 로그인한 사용자의 프로필 및 계정 상태 반환.")
    @ApiResponse(responseCode = "200", description = "조회 성공")
    @GetMapping("/me")
    public UserResponse me(@AuthenticationPrincipal UUID userId) {
        User user = userService.getById(userId);
        UserSettings settings = userSettingsService.getByUserId(userId);
        return UserResponse.from(user, settings, userService.reapplyAvailableAt(user), consentService.requirementFor(user),
                adminNotificationSettingsService.pushEnabled(user));
    }

    // REJECTED(24h)/PENDING(1h) 쿨다운 후 재신청 — CooldownException→429, IllegalStateException→400은 ProblemDetailExceptionHandler 처리
    @Operation(summary = "승인 재신청", description = "거절(24시간) 또는 대기(1시간) 쿨다운 이후 재신청 가능.")
    @ApiResponses({
            @ApiResponse(responseCode = "204", description = "재신청 성공"),
            @ApiResponse(responseCode = "400", description = "재신청 불가 상태"),
            @ApiResponse(responseCode = "429", description = "쿨다운 중 — 응답 body code=COOLDOWN_ACTIVE, retryAfter에 재신청 가능 시각(ISO-8601) 포함")
    })
    @PostMapping("/approval-requests")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void requestApproval(@AuthenticationPrincipal UUID userId) {
        userService.reapply(userId);
    }

    // 회원 탈퇴 — cascade로 계좌/거래내역/토큰 자동 삭제 (FK CASCADE + 블랙리스트 등재)
    @Operation(summary = "회원 탈퇴", description = "본인 계정 및 모든 연관 데이터(계좌, 거래내역 등)를 즉시 삭제합니다.")
    @ApiResponse(responseCode = "204", description = "탈퇴 성공")
    @DeleteMapping("/me")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteMe(@AuthenticationPrincipal UUID userId, HttpServletResponse response) {
        userService.deleteMe(userId);
        response.addHeader(HttpHeaders.SET_COOKIE, cookieHelper.clear().toString());
    }
}
