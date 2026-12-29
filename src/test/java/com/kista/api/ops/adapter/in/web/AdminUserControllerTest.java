package com.kista.api.ops.adapter.in.web;

import com.kista.shared.support.FixedClockTestConfig;
import com.kista.shared.platform.time.DateRangePreset;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.anyInt;
import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.PageQuery;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import java.time.LocalDate;
import com.kista.api.ops.application.service.AdminQueryService;
import com.kista.api.ops.domain.model.AccountSummaryResponse;
import com.kista.api.ops.domain.model.StrategyResponse;
import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.trading.domain.model.CycleRestartPolicy;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import tools.jackson.databind.ObjectMapper;
import com.kista.shared.platform.security.InternalTokenAuthFilter;
import com.kista.shared.platform.security.JwtAuthFilter;
import com.kista.shared.platform.security.SecurityConfig;
import com.kista.api.user.domain.model.UserSummary;
import com.kista.api.ops.application.service.AdminService;
import com.kista.shared.platform.security.TokenBlacklistPort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.kista.shared.support.WebMvcTestSupport.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.kista.api.ops.application.port.output.AppErrorLogPort;
import com.kista.api.user.domain.model.UserRole;
import com.kista.api.user.domain.model.UserStatus;
import com.kista.api.app.RootSecurityPolicy;

@WebMvcTest(AdminUserController.class)
@Import({SecurityConfig.class, RootSecurityPolicy.class, JwtAuthFilter.class, InternalTokenAuthFilter.class, FixedClockTestConfig.class})
@Execution(ExecutionMode.SAME_THREAD) // 병렬 실행 mock 오염 방지
class AdminUserControllerTest {

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @MockitoBean AppErrorLogPort appErrorLogPort;
    @MockitoBean JwtDecoder jwtDecoder;         // JwtDecoderConfig 실제 빈 생성 방지
    @MockitoBean TokenBlacklistPort tokenBlacklistPort; // JwtAuthFilter 블랙리스트 체크 의존성
    @MockitoBean AdminQueryService adminQueryService; // 사용자별 계좌 조회
    @MockitoBean AdminService adminUser;    // 컨트롤러 의존성 주입용

    private static final UUID ADMIN_UUID = UUID.fromString("00000000-0000-0000-0000-000000000002");

    // 테스트용 샘플 UserSummary 생성
    private UserSummary sampleUser(UUID id, Instant lastAccessedAt) {
        return new UserSummary(id, "테스트유저", UserStatus.PENDING, UserRole.USER, Instant.now(), lastAccessedAt);
    }

    @Test
    void listUsers_withAdminToken_returns200() throws Exception {
        UUID userId = UUID.randomUUID();
        when(adminUser.listPage(eq(UserStatus.PENDING), eq(LocalDate.of(2026, 7, 1)), eq(null), eq(PageQuery.of("c1", 10))))
                .thenReturn(new CursorPage<>(List.of(sampleUser(userId, Instant.parse("2026-07-02T03:04:05Z")), sampleUser(UUID.randomUUID(), null)), "next", true));

        mockMvc.perform(get("/api/admin/users").param("status", "PENDING").param("from", "2026-07-01")
                        .param("cursor", "c1").param("size", "10")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].status").value("PENDING"))
                .andExpect(jsonPath("$.items[0].lastAccessedAt").value("2026-07-02T03:04:05Z"))
                .andExpect(jsonPath("$.items[1].lastAccessedAt").value(nullValue()))
                .andExpect(jsonPath("$.nextCursor").value("next"))
                .andExpect(jsonPath("$.hasMore").value(true));
    }

    @Test
    void listUserAccounts_사용자의_계좌를_Items로_반환한다() throws Exception {
        UUID userId = UUID.randomUUID();
        when(adminQueryService.listUserAccounts(userId)).thenReturn(List.of());
        when(adminUser.listAll()).thenReturn(List.of());

        mockMvc.perform(get("/api/admin/users/{userId}/accounts", userId)
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray())
                .andExpect(jsonPath("$.hasMore").doesNotExist());
    }

    @Test
    void listUserAccounts_계좌와_전략에_원장을_싣지_않는다() throws Exception {
        // 사용자별 계좌(드롭다운용)는 원장을 조회하지 않는 계약 — ledger는 계좌·전략 모두 null
        UUID userId = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        AccountSummaryResponse account = new AccountSummaryResponse(accountId, userId, "메리츠 메인", "12345678-01",
                Broker.MERITZ, Instant.parse("2026-12-01T00:00:00Z"));
        when(adminQueryService.listUserAccounts(userId)).thenReturn(List.of(account));
        when(adminQueryService.listStrategiesByAccountIds(Set.of(accountId))).thenReturn(Map.of(accountId, List.of(
                new StrategyResponse(UUID.randomUUID(), accountId, StrategyType.INFINITE, StrategyStatus.ACTIVE,
                        StrategyTicker.SOXL, CycleRestartPolicy.REINVEST_ALL))));
        when(adminUser.listAll()).thenReturn(List.of());

        mockMvc.perform(get("/api/admin/users/{userId}/accounts", userId)
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(accountId.toString()))
                .andExpect(jsonPath("$.items[0].strategies[0].ticker").value("SOXL"))
                .andExpect(jsonPath("$.items[0].ledger").doesNotExist())
                .andExpect(jsonPath("$.items[0].strategies[0].ledger").doesNotExist());
    }

    @Test
    void approveUser_withAdminToken_returns204() throws Exception {
        doNothing().when(adminUser).approveUser(any(), any());

        mockMvc.perform(patch("/api/admin/users/{id}/status", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"ACTIVE\"}")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isNoContent());
    }

    @Test
    void rejectUser_withAdminToken_returns204() throws Exception {
        doNothing().when(adminUser).rejectUser(any(), any());

        mockMvc.perform(patch("/api/admin/users/{id}/status", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"REJECTED\"}")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isNoContent());
    }

    @Test
    void rejectUser_legacyReasonField_isIgnoredAndReturns204() throws Exception {
        // 옛 관리자 ui가 reason을 보내도 모르는 필드는 무시 — 400 회귀 방지
        UUID userId = UUID.randomUUID();
        doNothing().when(adminUser).rejectUser(any(), any());

        mockMvc.perform(patch("/api/admin/users/{id}/status", userId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"REJECTED\",\"reason\":\"허위 정보\"}")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isNoContent());

        verify(adminUser).rejectUser(ADMIN_UUID, userId);
    }

    @Test
    void changeRole_withAdminToken_returns204() throws Exception {
        doNothing().when(adminUser).changeRole(any(), any(), any());

        mockMvc.perform(patch("/api/admin/users/{id}/role", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"role\":\"ADMIN\"}")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isNoContent());
    }

    @Test
    void deleteUser_withAdminToken_returns204() throws Exception {
        doNothing().when(adminUser).deleteUser(any(), any());

        mockMvc.perform(delete("/api/admin/users/{id}", UUID.randomUUID())
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isNoContent());
    }

    @Test
    void listUsers_range는_고정_Clock_기준_from과_to_null을_서비스로_넘긴다() throws Exception {
        when(adminUser.listPage(any(), any(), any(), any()))
                .thenReturn(new CursorPage<>(List.of(), null, false));

        mockMvc.perform(get("/api/admin/users").param("range", "LAST_7_DAYS")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isOk());
        verify(adminUser).listPage(isNull(), eq(DateRangePreset.LAST_7_DAYS.startDate(LocalDate.now(FixedClockTestConfig.FIXED))), isNull(), any());
    }

    @Test
    void listUsers_range와_from을_함께_주면_400() throws Exception {
        mockMvc.perform(get("/api/admin/users").param("range", "LAST_7_DAYS").param("from", "2026-01-01")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void listUsers_from_to는_그대로_서비스로_넘긴다() throws Exception {
        when(adminUser.listPage(any(), any(), any(), any()))
                .thenReturn(new CursorPage<>(List.of(), null, false));

        mockMvc.perform(get("/api/admin/users").param("from", "2026-01-01").param("to", "2026-01-31")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isOk());
        verify(adminUser).listPage(isNull(), eq(LocalDate.of(2026, 1, 1)), eq(LocalDate.of(2026, 1, 31)), any());
    }

    @Test
    void updateStatus_status가_없으면_400이고_서비스를_부르지_않는다() throws Exception {
        mockMvc.perform(patch("/api/admin/users/{id}/status", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isBadRequest());
        org.mockito.Mockito.verifyNoInteractions(adminUser);
    }

    @Test
    void changeRole_role이_없으면_400이고_서비스를_부르지_않는다() throws Exception {
        mockMvc.perform(patch("/api/admin/users/{id}/role", UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isBadRequest());
        org.mockito.Mockito.verifyNoInteractions(adminUser);
    }
}
