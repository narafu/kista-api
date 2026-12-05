package com.kista.api.admin.adapter.in.web;

import com.kista.shared.support.FixedClockTestConfig;
import com.kista.shared.platform.time.DateRangePreset;
import java.time.LocalDate;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.anyInt;
import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.PageQuery;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import com.kista.shared.kernel.Broker;
import com.kista.shared.platform.security.InternalTokenAuthFilter;
import com.kista.shared.platform.security.JwtAuthFilter;
import com.kista.shared.platform.security.SecurityConfig;
import com.kista.api.admin.domain.model.StrategyResponse;
import com.kista.api.admin.application.service.AdminQueryService;
import com.kista.api.admin.application.service.AdminStrategyService;
import com.kista.api.admin.application.service.AdminService;
import com.kista.shared.platform.security.TokenBlacklistPort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.UUID;

import static com.kista.shared.support.WebMvcTestSupport.*;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.kista.api.admin.application.port.output.AppErrorLogPort;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.trading.domain.model.StrategyCycleSeedType;
import com.kista.api.web.RootSecurityPolicy;

@WebMvcTest(AdminAccountController.class)
@Import({SecurityConfig.class, RootSecurityPolicy.class, JwtAuthFilter.class, InternalTokenAuthFilter.class, FixedClockTestConfig.class})
@Execution(ExecutionMode.SAME_THREAD)
class AdminAccountControllerTest {

    @Autowired MockMvc mockMvc;
    @MockitoBean AppErrorLogPort appErrorLogPort;
    @MockitoBean JwtDecoder jwtDecoder;
    @MockitoBean TokenBlacklistPort tokenBlacklistPort; // JwtAuthFilter 블랙리스트 체크 의존성
    @MockitoBean AdminQueryService adminQueryService;
    @MockitoBean AdminService adminUser;
    @MockitoBean AdminStrategyService adminStrategy;

    private static final UUID ADMIN_UUID = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID USER_UUID  = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Test
    void listAccounts_anonymous_returns401() throws Exception {
        mockMvc.perform(get("/api/admin/accounts"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void listAccounts_userRole_returns403() throws Exception {
        mockMvc.perform(get("/api/admin/accounts")
                        .with(authentication(userTokenWithRole(USER_UUID))))
                .andExpect(status().isForbidden());
    }

    @Test
    void listAccounts_adminRole_returns200() throws Exception {
        UUID userId = UUID.randomUUID();
        when(adminQueryService.listAccountPage(eq(userId), eq(Broker.TOSS), eq(StrategyType.INFINITE),
                eq(null), eq(null), eq(PageQuery.of(null, 30))))
                .thenReturn(new CursorPage<>(List.of(), "n", true));
        when(adminUser.listAll()).thenReturn(List.of());

        mockMvc.perform(get("/api/admin/accounts").param("userId", userId.toString())
                        .param("broker", "TOSS").param("strategyType", "INFINITE").param("size", "30")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray())
                .andExpect(jsonPath("$.nextCursor").value("n"))
                .andExpect(jsonPath("$.hasMore").value(true));
    }

    @Test
    void listStrategiesByAccount_adminRole_returns200() throws Exception {
        UUID accountId = UUID.randomUUID();
        when(adminQueryService.listStrategies(accountId)).thenReturn(List.of(
                new StrategyResponse(UUID.randomUUID(), accountId, StrategyType.PRIVACY, StrategyStatus.ACTIVE,
                        StrategyTicker.SOXL, StrategyCycleSeedType.MAX)));

        mockMvc.perform(get("/api/admin/accounts/{accountId}/strategies", accountId)
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].type").value("PRIVACY"))
                .andExpect(jsonPath("$.items[0].ticker").value("SOXL"));
    }

    @Test
    void pauseStrategy_adminRole_returns204() throws Exception {
        UUID accountId = UUID.randomUUID();
        UUID strategyId = UUID.randomUUID();
        doNothing().when(adminStrategy).pauseStrategy(ADMIN_UUID, accountId, strategyId);

        mockMvc.perform(patch("/api/admin/accounts/{accountId}/strategies/{strategyId}/status", accountId, strategyId)
                        .with(authentication(adminToken(ADMIN_UUID)))
                        .contentType("application/json")
                        .content("{\"status\":\"PAUSED\"}"))
                .andExpect(status().isNoContent());
    }

    @Test
    void resumeStrategy_adminRole_returns204() throws Exception {
        UUID accountId = UUID.randomUUID();
        UUID strategyId = UUID.randomUUID();
        doNothing().when(adminStrategy).resumeStrategy(ADMIN_UUID, accountId, strategyId);

        mockMvc.perform(patch("/api/admin/accounts/{accountId}/strategies/{strategyId}/status", accountId, strategyId)
                        .with(authentication(adminToken(ADMIN_UUID)))
                        .contentType("application/json")
                        .content("{\"status\":\"ACTIVE\"}"))
                .andExpect(status().isNoContent());
    }

    @Test
    void listAccounts_range는_고정_Clock_기준_from과_to_null을_서비스로_넘긴다() throws Exception {
        when(adminQueryService.listAccountPage(any(), any(), any(), any(), any(), any()))
                .thenReturn(new CursorPage<>(List.of(), null, false));

        mockMvc.perform(get("/api/admin/accounts").param("range", "LAST_7_DAYS")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isOk());
        verify(adminQueryService).listAccountPage(isNull(), isNull(), isNull(), eq(DateRangePreset.LAST_7_DAYS.startDate(LocalDate.now(FixedClockTestConfig.FIXED))), isNull(), any());
    }

    @Test
    void listAccounts_range와_from을_함께_주면_400() throws Exception {
        mockMvc.perform(get("/api/admin/accounts").param("range", "LAST_7_DAYS").param("from", "2026-01-01")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void listAccounts_from_to는_그대로_서비스로_넘긴다() throws Exception {
        when(adminQueryService.listAccountPage(any(), any(), any(), any(), any(), any()))
                .thenReturn(new CursorPage<>(List.of(), null, false));

        mockMvc.perform(get("/api/admin/accounts").param("from", "2026-01-01").param("to", "2026-01-31")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isOk());
        verify(adminQueryService).listAccountPage(isNull(), isNull(), isNull(), eq(LocalDate.of(2026, 1, 1)), eq(LocalDate.of(2026, 1, 31)), any());
    }
}
