package com.kista.api.user.adapter.in.web;

import com.kista.shared.support.FixedClockTestConfig;
import com.kista.api.user.adapter.in.web.security.*;
import com.kista.shared.platform.security.*;
import com.kista.api.user.domain.model.User;
import com.kista.api.user.application.service.TokenService;
import com.kista.api.user.application.service.UserService;
import com.kista.api.user.application.port.output.UserPort;
import com.kista.api.support.DomainFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Profiles;
import org.springframework.http.ResponseCookie;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.kista.api.ops.adapter.out.persistence.audit.AppErrorLogStore;
import com.kista.api.user.domain.model.UserRole;
import com.kista.api.user.domain.model.UserStatus;
import com.kista.api.app.RootSecurityPolicy;

@WebMvcTest(DevAuthController.class)
@Import({SecurityConfig.class, RootSecurityPolicy.class, JwtAuthFilter.class, FixedClockTestConfig.class, InternalTokenAuthFilter.class})
@Execution(ExecutionMode.SAME_THREAD)
@ActiveProfiles("local")
@TestPropertySource(properties = {
        "jwt.signing-key={\"kty\":\"EC\",\"crv\":\"P-256\",\"x\":\"f83OJ3D2xF1Bg8vub9tLe1gHMzV76e8Tus9uPHvRVEU\",\"y\":\"x_FEzRu9m36HLN_tue659LNpXW6pCyStikYjKIWI5a0\",\"d\":\"jpsQnnGQmL-YBIffH1136cspYG6-0iY7X1fCE9-E9LI\",\"use\":\"sig\",\"alg\":\"ES256\",\"kid\":\"test-key-1\"}"
})
class DevAuthControllerTest {

    @Autowired MockMvc mockMvc;
    @MockitoBean AppErrorLogStore appErrorLogStore;
    @MockitoBean JwtDecoder jwtDecoder;
    @MockitoBean TokenBlacklistPort tokenBlacklistPort;         // JwtAuthFilter 블랙리스트 체크 의존성
    @MockitoBean UserService userService;
    @MockitoBean JwtIssuerService jwtIssuerService;
    @MockitoBean UserPort userPort;
    @MockitoBean com.kista.api.user.application.service.ConsentService consentService;
    @MockitoBean TokenService tokenService;                // RT 발급
    @MockitoBean RefreshTokenCookieHelper cookieHelper;    // RT 쿠키 설정

    private static final UUID DEV_USER_ID  = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID DEV_ADMIN_ID = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID DEV_E2E_ID   = UUID.fromString("00000000-0000-0000-0000-000000000003");

    private static final User MOCK_USER =
            DomainFixtures.userWithStatus(DEV_USER_ID, UserStatus.ACTIVE, UserRole.USER);

    private static final User MOCK_ADMIN_USER =
            DomainFixtures.userWithStatus(DEV_ADMIN_ID, UserStatus.ACTIVE, UserRole.ADMIN);

    @BeforeEach
    void setUp() {
        // devToken/devAdminToken 공통 stub — RT 발급 + 쿠키 설정 + AT 만료시간 (issue() 반환값만 테스트별 상이)
        when(tokenService.issueRefreshToken(any(), any(), any())).thenReturn("raw-rt");
        when(cookieHelper.issue(any())).thenReturn(ResponseCookie.from("rt", "raw-rt").build());
        when(jwtIssuerService.expiresInSeconds()).thenReturn(604800L);
    }

    // 운영 컨테이너에 local이 섞여 들어와도(prod,local) 인증 없는 토큰 발급이 열리면 안 된다
    @Test
    void prod와_local이_함께_켜져도_등록되지_않는다() {
        MockEnvironment prodWithLocal = new MockEnvironment();
        prodWithLocal.setActiveProfiles("prod", "local");
        assertThat(isRegistered(prodWithLocal)).isFalse();

        MockEnvironment localOnly = new MockEnvironment();
        localOnly.setActiveProfiles("local");
        assertThat(isRegistered(localOnly)).isTrue();
    }

    private static boolean isRegistered(MockEnvironment environment) {
        return environment.acceptsProfiles(Profiles.of(DevAuthController.class.getAnnotation(Profile.class).value()));
    }

    @Test
    void devApprove_returns_200() throws Exception {
        doNothing().when(userService).approve(DEV_USER_ID);

        mockMvc.perform(post("/api/auth/dev-approve/00000000-0000-0000-0000-000000000001")
                        .with(csrf()))
                .andExpect(status().isOk());
    }

    @Test
    void devToken_returns_token() throws Exception {
        when(userService.register(any(), any(), any())).thenReturn(MOCK_USER);
        doNothing().when(userService).approve(any());
        when(jwtIssuerService.issue(any(), any(), any(), any())).thenReturn("tok");

        mockMvc.perform(post("/api/auth/dev-token")
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("tok"));
        // 이미 ACTIVE — approve 호출 없음
        verify(userService, never()).approve(any());
    }

    @Test
    void devToken_신규_유저는_approve로_활성화한다() throws Exception {
        when(userService.register(any(), any(), any()))
                .thenReturn(DomainFixtures.userWithStatus(DEV_USER_ID, UserStatus.PENDING, UserRole.USER));
        when(jwtIssuerService.issue(any(), any(), any(), any())).thenReturn("tok");

        mockMvc.perform(post("/api/auth/dev-token")
                        .with(csrf()))
                .andExpect(status().isOk());
        verify(userService).approve(DEV_USER_ID);
    }

    @Test
    void devE2eToken은_dev_유저와_다른_고정_E2E_유저로_토큰을_발급한다() throws Exception {
        when(userService.register(any(), any(), any()))
                .thenReturn(DomainFixtures.userWithStatus(DEV_E2E_ID, UserStatus.PENDING, UserRole.USER));
        when(jwtIssuerService.issue(any(), any(), any(), any())).thenReturn("e2e-tok");

        mockMvc.perform(post("/api/auth/dev-e2e-token")
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("e2e-tok"));
        verify(userService).register("dev-e2e-user", "E2E 테스트 유저", DEV_E2E_ID);
        verify(userService).approve(DEV_E2E_ID);
        // dev 유저(...0001)가 아니라 E2E 유저로 RT·AT를 발급해야 한다
        verify(tokenService).issueRefreshToken(eq(DEV_E2E_ID), any(), any());
        verify(jwtIssuerService).issue(DEV_E2E_ID, UserRole.USER, UserStatus.ACTIVE, null);
    }

    @Test
    void devAdminToken_returns_token() throws Exception {
        when(userPort.findById(any())).thenReturn(Optional.of(MOCK_ADMIN_USER));
        when(jwtIssuerService.issue(any(), any(), any(), any())).thenReturn("admin-tok");

        mockMvc.perform(post("/api/auth/dev-admin-token")
                        .with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accessToken").value("admin-tok"));
    }
}
