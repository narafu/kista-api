package com.kista.api.admin.adapter.in.web;

import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.PageQuery;
import com.kista.shared.support.FixedClockTestConfig;
import com.kista.shared.platform.security.InternalTokenAuthFilter;
import com.kista.shared.platform.security.JwtAuthFilter;
import com.kista.shared.platform.security.SecurityConfig;
import com.kista.api.admin.domain.model.AdminAnomalies;
import com.kista.api.admin.domain.model.AppErrorLog;
import com.kista.api.admin.application.service.AdminQueryService;
import com.kista.api.admin.application.service.AdminService;
import com.kista.shared.platform.security.TokenBlacklistPort;
import com.kista.api.admin.application.port.output.AppErrorLogPort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import com.kista.api.web.RootSecurityPolicy;

import static com.kista.shared.support.WebMvcTestSupport.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AdminObservabilityController.class)
@Import({SecurityConfig.class, RootSecurityPolicy.class, JwtAuthFilter.class, InternalTokenAuthFilter.class, FixedClockTestConfig.class})
@Execution(ExecutionMode.SAME_THREAD)
class AdminObservabilityControllerTest {

    @Autowired MockMvc mockMvc;
    @MockitoBean JwtDecoder jwtDecoder;
    @MockitoBean TokenBlacklistPort tokenBlacklistPort;
    @MockitoBean AdminQueryService adminQueryService;
    @MockitoBean AdminService adminUser;
    @MockitoBean AppErrorLogPort appErrorLogPort;

    private static final UUID ADMIN_UUID = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID USER_UUID  = UUID.fromString("00000000-0000-0000-0000-000000000001");

    // ── 감사 로그 ──────────────────────────────────────────────────────────
    @Test
    void listAuditLogs_anonymous_returns401() throws Exception {
        mockMvc.perform(get("/api/admin/logs/audit"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void listAuditLogs_userRole_returns403() throws Exception {
        mockMvc.perform(get("/api/admin/logs/audit")
                        .with(authentication(userTokenWithRole(USER_UUID))))
                .andExpect(status().isForbidden());
    }

    @Test
    void listAuditLogs_adminRole_returns200() throws Exception {
        when(adminQueryService.listAuditLogs(eq(LocalDate.of(2026, 7, 1)), eq(LocalDate.of(2026, 7, 2)), eq(PageQuery.of("c", 5))))
                .thenReturn(new CursorPage<>(List.of(), "n", true));

        mockMvc.perform(get("/api/admin/logs/audit").param("from", "2026-07-01").param("to", "2026-07-02")
                        .param("cursor", "c").param("size", "5")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray())
                .andExpect(jsonPath("$.nextCursor").value("n"))
                .andExpect(jsonPath("$.hasMore").value(true));
    }

    // ── 오류 로그 ──────────────────────────────────────────────────────────
    @Test
    void listErrorLogs_anonymous_returns401() throws Exception {
        mockMvc.perform(get("/api/admin/logs/errors"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void listErrorLogs_userRole_returns403() throws Exception {
        mockMvc.perform(get("/api/admin/logs/errors")
                        .with(authentication(userTokenWithRole(USER_UUID))))
                .andExpect(status().isForbidden());
    }

    @Test
    void listErrorLogs_adminRole_returns200_with_list() throws Exception {
        AppErrorLog log = new AppErrorLog(
                UUID.randomUUID(), "TossApiException", "Toss 오류", "stack...",
                Map.of("caller", "TradingService"), Instant.now()
        );
        when(adminQueryService.listErrorLogs(eq(null), eq(null), eq(PageQuery.of(null, null))))
                .thenReturn(new CursorPage<>(List.of(log), null, false));

        mockMvc.perform(get("/api/admin/logs/errors")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].errorType").value("TossApiException"));
    }

    @Test
    void listErrorLogs_size_cursor_passedToService() throws Exception {
        when(adminQueryService.listErrorLogs(eq(null), eq(null), eq(PageQuery.of("c", 50))))
                .thenReturn(new CursorPage<>(List.of(), null, false));

        mockMvc.perform(get("/api/admin/logs/errors?size=50&cursor=c")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isOk());
    }

    // ── 이상 징후 ──────────────────────────────────────────────────────────
    @Test
    void getAnomalies_anonymous_returns401() throws Exception {
        mockMvc.perform(get("/api/admin/logs/anomalies"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void getAnomalies_userRole_returns403() throws Exception {
        mockMvc.perform(get("/api/admin/logs/anomalies")
                        .with(authentication(userTokenWithRole(USER_UUID))))
                .andExpect(status().isForbidden());
    }

    @Test
    void getAnomalies_adminRole_returns200() throws Exception {
        when(adminQueryService.getAnomalies(7, null, null))
                .thenReturn(new AdminAnomalies(List.of(), List.of()));
        when(adminUser.listAll()).thenReturn(List.of());

        mockMvc.perform(get("/api/admin/logs/anomalies")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.pausedAccounts").isArray())
                .andExpect(jsonPath("$.inactiveAccounts").isArray());
    }

    @Test
    void getAnomalies_withDateRange_passesRangeToService() throws Exception {
        when(adminQueryService.getAnomalies(7, LocalDate.of(2026, 1, 1), LocalDate.of(2026, 6, 1)))
                .thenReturn(new AdminAnomalies(List.of(), List.of()));
        when(adminUser.listAll()).thenReturn(List.of());

        mockMvc.perform(get("/api/admin/logs/anomalies?from=2026-01-01&to=2026-06-01")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isOk());
    }

}
