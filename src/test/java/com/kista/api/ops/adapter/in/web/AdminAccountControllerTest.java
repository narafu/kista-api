package com.kista.api.ops.adapter.in.web;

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
import com.kista.api.ops.domain.model.StrategyResponse;
import com.kista.api.ops.application.service.AdminAccountLedgerService;
import com.kista.api.ops.application.service.AdminQueryService;
import com.kista.api.ops.domain.model.AccountSummaryResponse;
import com.kista.api.ops.domain.model.AdminAccountLedgers;
import com.kista.shared.kernel.Currency;
import com.kista.tradingcore.trading.domain.model.AccountLedger;
import com.kista.api.ops.application.service.AdminStrategyService;
import com.kista.api.ops.application.service.AdminService;
import com.kista.shared.platform.security.TokenBlacklistPort;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

import static com.kista.shared.support.WebMvcTestSupport.*;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.kista.api.ops.adapter.out.persistence.audit.AppErrorLogStore;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.trading.domain.model.CycleRestartPolicy;
import com.kista.api.app.RootSecurityPolicy;

@WebMvcTest(AdminAccountController.class)
@Import({SecurityConfig.class, RootSecurityPolicy.class, JwtAuthFilter.class, InternalTokenAuthFilter.class, FixedClockTestConfig.class})
@Execution(ExecutionMode.SAME_THREAD)
class AdminAccountControllerTest {

    @Autowired MockMvc mockMvc;
    @MockitoBean AppErrorLogStore appErrorLogStore;
    @MockitoBean JwtDecoder jwtDecoder;
    @MockitoBean TokenBlacklistPort tokenBlacklistPort; // JwtAuthFilter 블랙리스트 체크 의존성
    @MockitoBean AdminQueryService adminQueryService;
    @MockitoBean AdminService adminUser;
    @MockitoBean AdminStrategyService adminStrategy;
    @MockitoBean AdminAccountLedgerService adminAccountLedger;

    // 실제 계약대로 요청한 계좌마다 합계 0 원장(전략 없음)을 돌려준다 — 원장 내용을 보는 테스트는 따로 스텁한다
    @BeforeEach
    void zeroLedgerByDefault() {
        when(adminAccountLedger.load(any())).thenAnswer(inv -> {
            List<AccountSummaryResponse> accounts = inv.getArgument(0);
            Map<UUID, AccountLedger> ledgers = accounts.stream().collect(Collectors.toMap(AccountSummaryResponse::id, a -> {
                Currency currency = a.broker().getCurrency();
                return new AccountLedger(currency, currency.round(BigDecimal.ZERO), currency.round(BigDecimal.ZERO), Map.of());
            }));
            return new AdminAccountLedgers(Map.of(), ledgers);
        });
    }

    private static final UUID ADMIN_UUID = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID USER_UUID  = UUID.fromString("00000000-0000-0000-0000-000000000001");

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
    void listAccounts_includes_account_and_strategy_ledger() throws Exception {
        UUID accountId = UUID.randomUUID();
        UUID strategyId = UUID.randomUUID();
        UUID archivedId = UUID.randomUUID();
        AccountSummaryResponse account = new AccountSummaryResponse(accountId, USER_UUID, "메리츠 메인", "12345678-01",
                Broker.MERITZ, Instant.parse("2026-12-01T00:00:00Z"));
        when(adminQueryService.listAccountPage(any(), any(), any(), any(), any(), any()))
                .thenReturn(new CursorPage<>(List.of(account), null, false));
        when(adminUser.listAll()).thenReturn(List.of());
        StrategyResponse active = new StrategyResponse(strategyId, accountId, StrategyType.INFINITE, StrategyStatus.ACTIVE,
                StrategyTicker.SOXL, CycleRestartPolicy.REINVEST_ALL);
        StrategyResponse archived = new StrategyResponse(archivedId, accountId, StrategyType.DCA, StrategyStatus.ARCHIVED,
                StrategyTicker.TQQQ, CycleRestartPolicy.REINVEST_ALL);
        AccountLedger ledger = new AccountLedger(Currency.USD, new BigDecimal("1200.50"), new BigDecimal("300.00"), Map.of(
                strategyId, new AccountLedger.StrategyLedger(new BigDecimal("10"), new BigDecimal("28.1234"),
                        new BigDecimal("1200.50"), new BigDecimal("300.00"))));
        when(adminAccountLedger.load(List.of(account))).thenReturn(new AdminAccountLedgers(
                Map.of(accountId, List.of(active, archived)), Map.of(accountId, ledger)));

        mockMvc.perform(get("/api/admin/accounts").with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].ledger.currency").value("USD"))
                .andExpect(jsonPath("$.items[0].ledger.deposit").value(1200.50))
                .andExpect(jsonPath("$.items[0].ledger.evaluation").value(300.00))
                .andExpect(jsonPath("$.items[0].strategies[0].ledger.holdings").value(10))
                .andExpect(jsonPath("$.items[0].strategies[0].ledger.avgPrice").value(28.1234))
                .andExpect(jsonPath("$.items[0].strategies[0].ledger.deposit").value(1200.50))
                .andExpect(jsonPath("$.items[0].strategies[1].ledger").doesNotExist()); // 원장 맵에 없는 전략은 null
    }

    @Test
    void listStrategiesByAccount_adminRole_returns200() throws Exception {
        UUID accountId = UUID.randomUUID();
        when(adminQueryService.listStrategies(accountId)).thenReturn(List.of(
                new StrategyResponse(UUID.randomUUID(), accountId, StrategyType.PRIVACY, StrategyStatus.ACTIVE,
                        StrategyTicker.SOXL, CycleRestartPolicy.REINVEST_ALL)));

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

    @Test
    void updateStrategyStatus_status가_없으면_400이고_서비스를_부르지_않는다() throws Exception {
        mockMvc.perform(patch("/api/admin/accounts/{accountId}/strategies/{strategyId}/status", UUID.randomUUID(), UUID.randomUUID())
                        .with(authentication(adminToken(ADMIN_UUID)))
                        .contentType("application/json")
                        .content("{}"))
                .andExpect(status().isBadRequest());
        org.mockito.Mockito.verifyNoInteractions(adminStrategy);
    }
}
