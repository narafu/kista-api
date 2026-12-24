package com.kista.api.app;

import com.kista.shared.platform.security.InternalTokenAuthFilter;
import com.kista.shared.platform.security.JwtAuthFilter;
import com.kista.shared.platform.security.SecurityConfig;
import com.kista.shared.platform.security.TokenBlacklistPort;
import com.kista.shared.support.FixedClockTestConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// SecurityConfig + RootSecurityPolicy 조합에서 무효·차단·만료 토큰과 REJECTED 사용자가 받는 결과 — 익명 인가 결과는 SecurityRouteTableTest의 표가 본다
@WebMvcTest(RootSecurityPolicyTest.ProbeController.class)
@Import({SecurityConfig.class, RootSecurityPolicy.class, JwtAuthFilter.class, FixedClockTestConfig.class, InternalTokenAuthFilter.class,
        RootSecurityPolicyTest.ProbeController.class})
@Execution(ExecutionMode.SAME_THREAD)
class RootSecurityPolicyTest {

    @Autowired MockMvc mockMvc;
    @MockitoBean JwtDecoder jwtDecoder; // JwtAuthFilter 의존성
    @MockitoBean TokenBlacklistPort tokenBlacklistPort; // JwtAuthFilter 블랙리스트 체크 의존성

    @RestController
    static class ProbeController {
        @GetMapping("/api/meta")
        String meta() { return "meta"; }

        @GetMapping("/api/auth/me")
        String me() { return "me"; }

        @PostMapping("/api/auth/approval-requests")
        String reapply() { return "reapply"; }

        @PostMapping("/api/auth/logout")
        String logout() { return "logout"; }

        @PostMapping("/api/auth/refresh")
        String refresh() { return "refresh"; }

        @PostMapping("/api/client-errors")
        String clientErrors() { return "ok"; }

        @GetMapping("/api/market/fear-greed")
        String market() { return "market"; }

        @GetMapping("/api/accounts/probe")
        String accounts() { return "accounts"; }

        @GetMapping("/api/admin/probe")
        String admin() { return "admin"; }
    }

    private static final UUID USER_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final String EXPIRED = "Bearer expired"; // 디코딩 실패(만료 포함)
    private static final String BLACKLISTED = "Bearer blacklisted"; // jti 블랙리스트
    private static final String STALE = "Bearer stale"; // role 변경 이전 발급

    private static Jwt jwt(String value, String jti, Instant issuedAt) {
        return Jwt.withTokenValue(value).header("alg", "ES256").subject(USER_ID.toString()).jti(jti).issuedAt(issuedAt).build();
    }

    private void stubInvalidTokens() {
        Instant now = Instant.now();
        when(jwtDecoder.decode("expired")).thenThrow(new BadJwtException("expired"));
        when(jwtDecoder.decode("blacklisted")).thenReturn(jwt("blacklisted", "jti-blk", now));
        when(jwtDecoder.decode("stale")).thenReturn(jwt("stale", "jti-stale", now.minusSeconds(60)));
        when(tokenBlacklistPort.isJtiBlacklisted("jti-blk")).thenReturn(true);
        when(tokenBlacklistPort.isJtiBlacklisted("jti-stale")).thenReturn(false);
        when(tokenBlacklistPort.isBlacklisted(any())).thenReturn(false);
        when(tokenBlacklistPort.claimsChangedAt(USER_ID)).thenReturn(now);
    }

    @Test
    void publicReadRoutes_invalidTokenFallsBackToAnonymous() throws Exception {
        stubInvalidTokens();
        for (String token : new String[]{EXPIRED, BLACKLISTED, STALE}) {
            mockMvc.perform(get("/api/meta").header("Authorization", token)).andExpect(status().isOk());
            mockMvc.perform(get("/api/market/fear-greed").header("Authorization", token)).andExpect(status().isOk());
            mockMvc.perform(post("/api/client-errors").header("Authorization", token)).andExpect(status().isOk());
            // 로그아웃은 무효 AT여도 컨트롤러에 닿아야 RT를 지운다
            mockMvc.perform(post("/api/auth/logout").header("Authorization", token)).andExpect(status().isOk());
        }
    }

    @Test
    void nonPublicRoutes_invalidTokenStays401() throws Exception {
        stubInvalidTokens();
        mockMvc.perform(post("/api/meta").header("Authorization", EXPIRED)).andExpect(status().isUnauthorized()); // 메서드 불일치
        mockMvc.perform(get("/api/accounts/probe").header("Authorization", EXPIRED)).andExpect(status().isUnauthorized());
        mockMvc.perform(get("/api/accounts/probe").header("Authorization", BLACKLISTED))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error").value("TOKEN_BLACKLISTED"));
    }

    @Test
    void authRoutes_invalidTokenStays401WithErrorBody() throws Exception {
        stubInvalidTokens();
        mockMvc.perform(get("/api/auth/me").header("Authorization", EXPIRED))
                .andExpect(status().isUnauthorized()).andExpect(content().string(""));
        mockMvc.perform(get("/api/auth/me").header("Authorization", BLACKLISTED))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error").value("TOKEN_BLACKLISTED"));
        mockMvc.perform(get("/api/auth/me").header("Authorization", STALE))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error").value("TOKEN_STALE_ROLE"));
        mockMvc.perform(post("/api/auth/refresh").header("Authorization", EXPIRED)).andExpect(status().isUnauthorized());
        mockMvc.perform(post("/api/auth/refresh").header("Authorization", BLACKLISTED))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error").value("TOKEN_BLACKLISTED"));
    }

    // Redis 장애는 토큰 문제가 아니다 — 401이면 ui가 갱신 뒤 다시 401을 받아 전 사용자를 로그아웃시키므로 503으로 알린다
    @Test
    void blacklistUnavailable_returns503AndKeepsPublicRoutesOpen() throws Exception {
        when(jwtDecoder.decode("valid")).thenReturn(jwt("valid", "jti-valid", Instant.now()));
        when(tokenBlacklistPort.isJtiBlacklisted("jti-valid")).thenThrow(new QueryTimeoutException("redis"));

        mockMvc.perform(get("/api/accounts/probe").header("Authorization", "Bearer valid"))
                .andExpect(status().isServiceUnavailable()).andExpect(jsonPath("$.error").value("AUTH_UNAVAILABLE"));
        mockMvc.perform(get("/api/meta").header("Authorization", "Bearer valid")).andExpect(status().isOk());
    }

    // 승인된(ACTIVE) AT만 일반 경로를 연다 — 대기·반려·상태 클레임 없는 AT는 승인 화면이 쓰는 경로만 쓴다
    @Test
    void onlyActiveUserReachesGeneralRoutes() throws Exception {
        for (String userStatus : new String[]{"ACTIVE", "PENDING", "REJECTED", null}) {
            Jwt.Builder token = Jwt.withTokenValue("at").header("alg", "ES256").subject(USER_ID.toString())
                    .jti("jti-at").claim("role", "USER").issuedAt(Instant.now());
            if (userStatus != null) token.claim("status", userStatus);
            when(jwtDecoder.decode("at")).thenReturn(token.build());

            mockMvc.perform(get("/api/accounts/probe").header("Authorization", "Bearer at"))
                    .andExpect("ACTIVE".equals(userStatus) ? status().isOk() : status().isForbidden());
            mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer at")).andExpect(status().isOk());
        }
    }

    // 신규는 바로, 기존 회원은 기한이 지난 순간부터 403 CONSENT_REQUIRED — ui는 code로 동의 화면을 띄운다
    @Test
    void consentClaim_blocksWithProblemDetail() throws Exception {
        Instant now = Instant.now(FixedClockTestConfig.FIXED);
        expectConsent("SIGNUP", null, false);
        expectConsent("EXISTING", now.plusSeconds(1), true);
        expectConsent("EXISTING", now, false);
        expectConsent("EXISTING", null, false); // 기한이 빠진 토큰은 막는 쪽으로
        expectConsent(null, null, true);
    }

    private void expectConsent(String consent, Instant dueAt, boolean open) throws Exception {
        Jwt.Builder token = Jwt.withTokenValue("at").header("alg", "ES256").subject(USER_ID.toString())
                .jti("jti-at").claim("role", "USER").claim("status", "ACTIVE").issuedAt(Instant.now());
        if (consent != null) token.claim("consent", consent);
        if (dueAt != null) token.claim("consentDueAt", dueAt.getEpochSecond());
        when(jwtDecoder.decode("at")).thenReturn(token.build());

        var result = mockMvc.perform(get("/api/accounts/probe").header("Authorization", "Bearer at"));
        if (open) {
            result.andExpect(status().isOk());
        } else {
            result.andExpect(status().isForbidden())
                    .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                    .andExpect(jsonPath("$.code").value("CONSENT_REQUIRED"))
                    .andExpect(jsonPath("$.error").doesNotExist());
        }
        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer at")).andExpect(status().isOk());
    }

    @Test
    void rejectedUser_freshAtReachesMeAndReapply() throws Exception {
        Instant now = Instant.now();
        // 반려로 상태가 바뀐 뒤(claimsChangedAt=now) 발급한 REJECTED AT는 통과, 이전 AT는 TOKEN_STALE_ROLE
        when(jwtDecoder.decode("fresh")).thenReturn(Jwt.withTokenValue("fresh").header("alg", "ES256").subject(USER_ID.toString())
                .jti("jti-fresh").claim("status", "REJECTED").issuedAt(now).build());
        when(jwtDecoder.decode("old")).thenReturn(jwt("old", "jti-old", now.minusSeconds(60)));
        when(tokenBlacklistPort.isJtiBlacklisted(any())).thenReturn(false);
        when(tokenBlacklistPort.isBlacklisted(any())).thenReturn(false);
        when(tokenBlacklistPort.claimsChangedAt(USER_ID)).thenReturn(now);

        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer fresh")).andExpect(status().isOk());
        mockMvc.perform(post("/api/auth/approval-requests").header("Authorization", "Bearer fresh")).andExpect(status().isOk());
        mockMvc.perform(get("/api/auth/me").header("Authorization", "Bearer old"))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.error").value("TOKEN_STALE_ROLE"));
    }

    @Test
    void adminRoleWithoutActiveStatus_getsNoAdminAuthority() throws Exception {
        Instant now = Instant.now();
        // 반려·대기 상태로 남은 ADMIN 계정의 AT는 관리자 API에서 403, 승인된 ADMIN AT만 통과
        when(jwtDecoder.decode("rejected-admin")).thenReturn(Jwt.withTokenValue("rejected-admin").header("alg", "ES256")
                .subject(USER_ID.toString()).jti("jti-ra").claim("role", "ADMIN").claim("status", "REJECTED").issuedAt(now).build());
        when(jwtDecoder.decode("pending-admin")).thenReturn(Jwt.withTokenValue("pending-admin").header("alg", "ES256")
                .subject(USER_ID.toString()).jti("jti-pa").claim("role", "ADMIN").claim("status", "PENDING").issuedAt(now).build());
        when(jwtDecoder.decode("active-admin")).thenReturn(Jwt.withTokenValue("active-admin").header("alg", "ES256")
                .subject(USER_ID.toString()).jti("jti-aa").claim("role", "ADMIN").claim("status", "ACTIVE").issuedAt(now).build());
        when(tokenBlacklistPort.isJtiBlacklisted(any())).thenReturn(false);
        when(tokenBlacklistPort.isBlacklisted(any())).thenReturn(false);
        when(tokenBlacklistPort.claimsChangedAt(USER_ID)).thenReturn(now);

        mockMvc.perform(get("/api/admin/probe").header("Authorization", "Bearer rejected-admin")).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/admin/probe").header("Authorization", "Bearer pending-admin")).andExpect(status().isForbidden());
        mockMvc.perform(get("/api/admin/probe").header("Authorization", "Bearer active-admin")).andExpect(status().isOk());
        // 반려된 관리자도 재신청 경로는 그대로 쓴다
        mockMvc.perform(post("/api/auth/approval-requests").header("Authorization", "Bearer rejected-admin")).andExpect(status().isOk());
    }
}
