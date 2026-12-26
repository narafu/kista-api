package com.kista.api.user.adapter.in.web;

import com.kista.shared.support.FixedClockTestConfig;
import com.kista.api.user.domain.model.UserStatus;

import com.kista.api.user.adapter.in.web.security.*;
import com.kista.shared.platform.security.*;
import com.kista.api.user.domain.auth.InvalidRefreshTokenException;
import com.kista.api.user.domain.auth.TokenRefreshResult;
import com.kista.api.user.domain.model.ConsentItem;
import com.kista.api.user.domain.model.ConsentKind;
import com.kista.api.user.domain.model.ConsentRequirement;
import com.kista.api.user.domain.model.User;
import com.kista.api.user.application.service.AdminNotificationSettingsService;
import com.kista.api.user.application.service.UserSettingsService;
import com.kista.api.user.application.service.TokenService;
import com.kista.api.user.application.service.UserService;
import com.kista.api.support.DomainFixtures;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
import com.kista.api.ops.adapter.out.persistence.audit.AppErrorLogStore;
import com.kista.shared.kernel.NotificationChannel;
import com.kista.api.user.domain.model.UserRole;
import com.kista.api.user.domain.model.UserSettings;
import com.kista.api.app.RootSecurityPolicy;

@WebMvcTest(AuthController.class)
@Import({SecurityConfig.class, RootSecurityPolicy.class, JwtAuthFilter.class, FixedClockTestConfig.class, InternalTokenAuthFilter.class,
         RefreshTokenCookieHelper.class})
@Execution(ExecutionMode.SAME_THREAD)
class AuthControllerTokenTest {

    @Autowired MockMvc mockMvc;

    @MockitoBean AppErrorLogStore appErrorLogStore;
    @MockitoBean UserService userService;
    @MockitoBean TokenService tokenService;
    @MockitoBean com.kista.api.user.application.service.ConsentService consentService;
    @MockitoBean JwtIssuerService jwtIssuerService;
    @MockitoBean JwtDecoder jwtDecoder;
    @MockitoBean TokenBlacklistPort tokenBlacklistPort;
    @MockitoBean AdminNotificationSettingsService adminNotificationSettingsService;
    @MockitoBean UserSettingsService userSettingsService;

    private static final UUID USER_ID = UUID.randomUUID();

    // 다시 로그인할 때 브라우저가 들고 있던 RT를 넘겨 이 브라우저의 옛 세션만 끝낸다
    @Test
    void kakaoCallback_passesPresentedRefreshToken() throws Exception {
        User user = stubUser(USER_ID);
        given(userService.login(any(), any())).willReturn(user);
        given(tokenService.issueRefreshToken(any(), any(), any())).willReturn("newRawRt");
        given(userSettingsService.getByUserId(any())).willReturn(UserSettings.defaultFor(USER_ID));
        given(jwtIssuerService.issue(any(), any(), any(), any())).willReturn("newAt");

        mockMvc.perform(post("/api/auth/kakao/callback")
                        .contentType("application/json").content("{\"code\":\"c\",\"redirectUri\":\"r\"}")
                        .header("User-Agent", "ua")
                        .cookie(new jakarta.servlet.http.Cookie("refresh_token", "oldRawRt")))
                .andExpect(status().isOk());

        org.mockito.Mockito.verify(tokenService).issueRefreshToken(USER_ID, "ua", "oldRawRt");
    }

    @Test
    void refresh_validCookie_returns200AndSetsNewCookie() throws Exception {
        var result = new TokenRefreshResult(USER_ID, UserRole.USER, UserStatus.ACTIVE, null, "newRawRt", Duration.ofDays(3));
        User user = stubUser(USER_ID);
        given(tokenService.refresh(anyString(), any())).willReturn(result);
        given(userService.getById(any())).willReturn(user);
        given(jwtIssuerService.issue(any(), any(), any(), any())).willReturn("newAt");
        given(jwtIssuerService.expiresInSeconds()).willReturn(900L);

        mockMvc.perform(post("/api/auth/refresh")
                        .cookie(new jakarta.servlet.http.Cookie("refresh_token", "someRawRt")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("newAt"))
                .andDo(r -> org.mockito.Mockito.verify(jwtIssuerService).issue(USER_ID, UserRole.USER, UserStatus.ACTIVE, null))
                // 쿠키 수명은 새 RT의 남은 수명(3일)과 같다 — 로그인 후 90일에 가까우면 5일보다 짧다
                .andExpect(header().string(HttpHeaders.SET_COOKIE, org.hamcrest.Matchers.containsString("Max-Age=259200")))
                // ui가 같은 출처로 중계하므로 다른 사이트 요청에는 실리지 않아야 한다
                .andExpect(header().string(HttpHeaders.SET_COOKIE, org.hamcrest.Matchers.containsString("SameSite=Lax")));
    }

    // kista-ui 서버는 Caddy 내부 리스너(http://caddy:8080)로 호출하고 받은 Set-Cookie를 브라우저에 그대로 중계한다 —
    // 요청이 http여도 RT 쿠키는 설정값(기본 Secure·SameSite=Lax)으로 나가고 Domain이 없어야 한다(RefreshTokenCookieHelper 불변 조건)
    @Test
    @DisplayName("내부 리스너 http 요청에도 RT 쿠키는 Secure·SameSite=Lax, Domain 없음")
    void refresh_viaInternalHttpListener_keepsConfiguredCookieAttributes() throws Exception {
        given(tokenService.refresh(anyString(), any()))
                .willReturn(new TokenRefreshResult(USER_ID, UserRole.USER, UserStatus.ACTIVE, null, "newRawRt", Duration.ofDays(3)));
        given(userService.getById(any())).willReturn(stubUser(USER_ID));
        given(jwtIssuerService.issue(any(), any(), any(), any())).willReturn("newAt");
        given(jwtIssuerService.expiresInSeconds()).willReturn(900L);

        mockMvc.perform(post("http://caddy:8080/api/auth/refresh")
                        .secure(false)
                        // 실제 내부 리스너 요청 모양 그대로 — ForwardedHeaderFilter 등을 켜면 이 헤더가 반영돼 테스트가 깨진다
                        .header("X-Forwarded-Proto", "http")
                        .cookie(new jakarta.servlet.http.Cookie("refresh_token", "someRawRt")))
                .andExpect(status().isOk())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, org.hamcrest.Matchers.allOf(
                        org.hamcrest.Matchers.containsString("Secure"),
                        org.hamcrest.Matchers.containsString("SameSite=Lax"),
                        org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsStringIgnoringCase("Domain=")))));
    }

    @Test
    void refresh_noCookie_returns401() throws Exception {
        mockMvc.perform(post("/api/auth/refresh"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void refresh_invalidToken_returns401() throws Exception {
        given(tokenService.refresh(anyString(), any()))
                .willThrow(new InvalidRefreshTokenException("유효하지 않은 refresh token"));

        mockMvc.perform(post("/api/auth/refresh")
                        .cookie(new jakarta.servlet.http.Cookie("refresh_token", "badToken")))
                .andExpect(status().isUnauthorized()); // ProblemDetailExceptionHandler: InvalidRefreshTokenException → 401
    }

    @Test
    void logout_withCookie_returns204AndClearsCookie() throws Exception {
        mockMvc.perform(post("/api/auth/logout")
                        .cookie(new jakarta.servlet.http.Cookie("refresh_token", "someRt")))
                .andExpect(status().isNoContent())
                .andExpect(header().exists(HttpHeaders.SET_COOKIE)); // maxAge=0 쿠키
    }

    @Test
    void logout_noCookie_returns204() throws Exception {
        mockMvc.perform(post("/api/auth/logout"))
                .andExpect(status().isNoContent());
    }

    @Test
    void logout_noCookieWithAccessToken_stillBlocksJti() throws Exception {
        Instant expiresAt = Instant.now().plusSeconds(600);
        given(jwtDecoder.decode("validAt")).willReturn(Jwt.withTokenValue("validAt").header("alg", "ES256")
                .subject(USER_ID.toString()).jti("jti-logout").issuedAt(Instant.now()).expiresAt(expiresAt).build());

        mockMvc.perform(post("/api/auth/logout").header(HttpHeaders.AUTHORIZATION, "Bearer validAt"))
                .andExpect(status().isNoContent());

        org.mockito.Mockito.verify(tokenService).logout(null, "jti-logout", expiresAt, USER_ID);
    }

    @Test
    @DisplayName("jti 블랙리스트 차단 — 401 + JSON body TOKEN_BLACKLISTED 반환")
    void request_jtiBlacklisted_returns401WithJsonBody() throws Exception {
        String jti = "blacklisted-jti";
        Jwt jwt = Jwt.withTokenValue("test-at")
                .header("alg", "ES256")
                .jti(jti)
                .claim("sub", USER_ID.toString())
                .claim("role", "USER")
                .expiresAt(Instant.now().plusSeconds(3600))
                .build();
        given(jwtDecoder.decode(anyString())).willReturn(jwt);
        given(tokenBlacklistPort.isJtiBlacklisted(jti)).willReturn(true); // jti 블랙리스트 hit
        given(tokenBlacklistPort.isBlacklisted(any())).willReturn(false);

        mockMvc.perform(get("/api/auth/me")
                        .header("Authorization", "Bearer test-at"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentType("application/json;charset=UTF-8"))
                .andExpect(jsonPath("$.error").value("TOKEN_BLACKLISTED"));
    }

    @Test
    @DisplayName("userId 블랙리스트 차단 — 401 + JSON body TOKEN_BLACKLISTED 반환")
    void request_userIdBlacklisted_returns401WithJsonBody() throws Exception {
        String jti = "valid-jti";
        Jwt jwt = Jwt.withTokenValue("test-at")
                .header("alg", "ES256")
                .jti(jti)
                .claim("sub", USER_ID.toString())
                .claim("role", "USER")
                .expiresAt(Instant.now().plusSeconds(3600))
                .build();
        given(jwtDecoder.decode(anyString())).willReturn(jwt);
        given(tokenBlacklistPort.isJtiBlacklisted(jti)).willReturn(false); // jti 정상
        given(tokenBlacklistPort.isBlacklisted(USER_ID)).willReturn(true); // userId 블랙리스트 hit

        mockMvc.perform(get("/api/auth/me")
                        .header("Authorization", "Bearer test-at"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentType("application/json;charset=UTF-8"))
                .andExpect(jsonPath("$.error").value("TOKEN_BLACKLISTED"));
    }

    @Test
    @DisplayName("jti null이어도 userId 블랙리스트 체크 수행 — 차단 시 401 반환")
    void request_jtiNullUserIdBlacklisted_returns401() throws Exception {
        // jti 없는 JWT (getId() → null)
        Jwt jwt = Jwt.withTokenValue("test-at")
                .header("alg", "ES256")
                .claim("sub", USER_ID.toString())
                .claim("role", "USER")
                .expiresAt(Instant.now().plusSeconds(3600))
                .build();
        given(jwtDecoder.decode(anyString())).willReturn(jwt);
        given(tokenBlacklistPort.isBlacklisted(USER_ID)).willReturn(true); // userId 블랙리스트 hit

        mockMvc.perform(get("/api/auth/me")
                        .header("Authorization", "Bearer test-at"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.error").value("TOKEN_BLACKLISTED"));
    }

    private User stubUser(UUID id) {
        return DomainFixtures.activeUser(id, NotificationChannel.FCM);
    }

    private static final ConsentRequirement CONSENT = new ConsentRequirement(ConsentKind.EXISTING, "v1",
            List.of(ConsentItem.TERMS), Instant.parse("2027-03-30T15:00:00Z"));

    // ui가 푸시 기기를 등록·해지할지 정하는 값 — 로그인 직후와 새로고침 모두 같아야 한다
    @Test
    void 로그인과_내_정보_응답에_pushEnabled를_싣는다() throws Exception {
        User user = stubUser(USER_ID);
        given(userService.login(any(), any())).willReturn(user);
        given(userService.getById(USER_ID)).willReturn(user);
        given(tokenService.issueRefreshToken(any(), any(), any())).willReturn("rt");
        given(jwtIssuerService.issue(any(), any(), any(), any())).willReturn("at");
        given(userSettingsService.getByUserId(USER_ID)).willReturn(UserSettings.defaultFor(USER_ID));
        given(adminNotificationSettingsService.pushEnabled(user)).willReturn(true);

        mockMvc.perform(post("/api/auth/kakao/callback").contentType("application/json")
                        .content("{\"code\":\"c\",\"redirectUri\":\"https://app/callback\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.pushEnabled").value(true));
        mockMvc.perform(get("/api/auth/me").with(org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors
                        .authentication(com.kista.shared.support.WebMvcTestSupport.userTokenWithRole(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pushEnabled").value(true));
    }

    // 갱신은 로그인해 있는 기존 회원의 AT에 동의 클레임이 붙는 유일한 경로다
    @Test
    void refresh_passesConsentToAccessToken() throws Exception {
        given(tokenService.refresh(anyString(), any()))
                .willReturn(new TokenRefreshResult(USER_ID, UserRole.USER, UserStatus.ACTIVE, CONSENT, "newRawRt", Duration.ofDays(3)));

        mockMvc.perform(post("/api/auth/refresh").cookie(new jakarta.servlet.http.Cookie("refresh_token", "raw"))).andExpect(status().isOk());

        org.mockito.Mockito.verify(jwtIssuerService).issue(USER_ID, UserRole.USER, UserStatus.ACTIVE, CONSENT);
    }

    @Test
    void login_passesConsentToAccessTokenAndBody() throws Exception {
        User user = stubUser(USER_ID);
        given(userService.login(any(), any())).willReturn(user);
        given(consentService.requirementFor(user)).willReturn(CONSENT);
        given(tokenService.issueRefreshToken(any(), any(), any())).willReturn("raw");
        given(jwtIssuerService.issue(user.id(), user.role(), user.status(), CONSENT)).willReturn("at");
        given(userSettingsService.getByUserId(any())).willReturn(com.kista.api.user.domain.model.UserSettings.defaultFor(USER_ID));

        mockMvc.perform(post("/api/auth/kakao/callback").contentType("application/json").content("{\"code\":\"c\",\"redirectUri\":\"r\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.user.consent.kind").value("EXISTING"))
                .andExpect(jsonPath("$.user.consent.dueAt").value("2027-03-30T15:00:00Z"));

        org.mockito.Mockito.verify(jwtIssuerService).issue(user.id(), user.role(), user.status(), CONSENT);
    }
}
