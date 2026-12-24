package com.kista.api.ops.adapter.in.web;

import com.kista.shared.support.FixedClockTestConfig;
import com.kista.shared.platform.time.DateRangePreset;
import static org.mockito.ArgumentMatchers.anyInt;
import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.PageQuery;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.shared.kernel.Broker;
import com.kista.shared.platform.security.InternalTokenAuthFilter;
import com.kista.shared.platform.security.JwtAuthFilter;
import com.kista.shared.platform.security.SecurityConfig;
import com.kista.api.ops.domain.model.TradeCorrectionResponse;
import com.kista.api.ops.domain.model.OrderResponse;
import com.kista.tradingcore.trading.domain.model.AdminOrderFilter;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.OrderTiming;
import com.kista.shared.kernel.OrderDirection;
import com.kista.api.ops.application.service.AdminQueryService;
import com.kista.api.ops.application.service.AdminTradeCorrectionService;
import com.kista.api.ops.application.service.AdminService;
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
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.math.BigDecimal;
import java.time.LocalDate;

import static com.kista.shared.support.WebMvcTestSupport.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.kista.api.ops.adapter.out.persistence.audit.AppErrorLogStore;
import com.kista.api.user.domain.model.UserRole;
import com.kista.api.user.domain.model.UserStatus;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.api.app.RootSecurityPolicy;

@WebMvcTest(AdminTradeController.class)
@Import({SecurityConfig.class, RootSecurityPolicy.class, JwtAuthFilter.class, InternalTokenAuthFilter.class, FixedClockTestConfig.class})
@Execution(ExecutionMode.SAME_THREAD)
class AdminTradeControllerTest {

    @Autowired MockMvc mockMvc;
    @MockitoBean AppErrorLogStore appErrorLogStore;
    @MockitoBean JwtDecoder jwtDecoder;
    @MockitoBean TokenBlacklistPort tokenBlacklistPort; // JwtAuthFilter 블랙리스트 체크 의존성
    @MockitoBean AdminQueryService adminQueryService;
    @MockitoBean AdminService adminUser;
    @MockitoBean AdminTradeCorrectionService adminTradeCorrection;

    private static final UUID ADMIN_UUID = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final UUID ORDER_ACCOUNT_ID = UUID.fromString("00000000-0000-0000-0000-000000000020");
    private static final UUID ORDER_STRATEGY_ID = UUID.fromString("00000000-0000-0000-0000-000000000030");

    @Test
    void listTrades_adminRole_returns200() throws Exception {
        when(adminQueryService.listTrades(any(), any(PageQuery.class)))
                .thenReturn(new CursorPage<>(List.of(), null, false));
        when(adminQueryService.listAccounts()).thenReturn(List.of());
        when(adminUser.listAll()).thenReturn(List.of());

        mockMvc.perform(get("/api/admin/trades")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray())
                .andExpect(jsonPath("$.hasMore").value(false))
                .andExpect(jsonPath("$.nextCursor").doesNotExist());
    }

    @Test
    void listTrades_필터와_커서_size를_서비스로_전달하고_nextCursor를_싣는다() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID accountId = UUID.randomUUID();
        UUID strategyId = UUID.randomUUID();
        when(adminQueryService.listTrades(eq(new AdminOrderFilter(LocalDate.of(2026, 7, 1), LocalDate.of(2026, 7, 31),
                userId, accountId, strategyId, OrderDirection.SELL, OrderStatus.FILLED)), eq(PageQuery.of("abc", 20))))
                .thenReturn(new CursorPage<>(List.of(), "next-cursor", true));
        when(adminQueryService.listAccounts()).thenReturn(List.of());
        when(adminUser.listAll()).thenReturn(List.of());

        mockMvc.perform(get("/api/admin/trades")
                        .param("userId", userId.toString()).param("accountId", accountId.toString())
                        .param("strategyId", strategyId.toString())
                        .param("direction", "SELL").param("status", "FILLED")
                        .param("from", "2026-07-01").param("to", "2026-07-31")
                        .param("cursor", "abc").param("size", "20")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasMore").value(true))
                .andExpect(jsonPath("$.nextCursor").value("next-cursor"));
    }

    @Test
    void listTrades_accountNotInMap_currencyNull() throws Exception {
        UUID accountId = UUID.fromString("00000000-0000-0000-0000-000000000020");
        UUID cycleId = UUID.fromString("00000000-0000-0000-0000-000000000040");
        // 계좌 목록이 비어 accountMap에 없음 → 통화를 알 수 없어 null
        when(adminQueryService.listAccounts()).thenReturn(List.of());
        when(adminUser.listAll()).thenReturn(List.of());
        when(adminQueryService.listTrades(any(), any(PageQuery.class))).thenReturn(new CursorPage<>(List.of(
                new OrderResponse(UUID.fromString("00000000-0000-0000-0000-000000000050"), accountId, cycleId,
                        LocalDate.of(2026, 7, 1), StrategyTicker.SOXL, OrderType.LIMIT, OrderTiming.AT_OPEN, OrderDirection.SELL,
                        "SELL_01", BigDecimal.valueOf(2), new BigDecimal("267.37"), OrderStatus.PLACED, "BROKER-1", null, null)), null, false));
        when(adminQueryService.getStrategySummariesByCycleIds(java.util.Set.of(cycleId))).thenReturn(java.util.Map.of());

        mockMvc.perform(get("/api/admin/trades").with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items.length()").value(1))
                .andExpect(jsonPath("$.items[0].ticker").value("SOXL"))
                .andExpect(jsonPath("$.items[0].currency").doesNotExist());
    }

    @Test
    void correctManualFills_adminRole_returns200() throws Exception {
        String body = """
                {
                  "userId": "00000000-0000-0000-0000-000000000010",
                  "accountId": "00000000-0000-0000-0000-000000000020",
                  "strategyId": "00000000-0000-0000-0000-000000000030",
                  "fills": [
                    {
                      "tradeDate": "2026-07-01",
                      "direction": "SELL",
                      "quantity": 2,
                      "price": 267.37,
                      "externalOrderId": "MANUAL-1"
                    }
                  ]
                }
                """;
        when(adminTradeCorrection.correctManualFills(org.mockito.ArgumentMatchers.eq(ADMIN_UUID), org.mockito.ArgumentMatchers.any()))
                .thenReturn(new TradeCorrectionResponse(
                        UUID.fromString("00000000-0000-0000-0000-000000000010"),
                        UUID.fromString("00000000-0000-0000-0000-000000000020"),
                        UUID.fromString("00000000-0000-0000-0000-000000000030"),
                        1,
                        java.math.BigDecimal.ZERO,
                        null,
                        new java.math.BigDecimal("7200.05"),
                        StrategyStatus.PAUSED,
                        true,
                        java.time.LocalDate.of(2026, 7, 1)
                ));

        mockMvc.perform(post("/api/admin/trades/manual-fills")
                        .with(csrf())
                        .with(authentication(adminToken(ADMIN_UUID)))
                        .contentType("application/json")
                        .content(body))
                .andExpect(status().isOk());

        verify(adminTradeCorrection).correctManualFills(org.mockito.ArgumentMatchers.eq(ADMIN_UUID), org.mockito.ArgumentMatchers.any());
    }

    @Test
    void listTrades_range는_고정_Clock_기준_from과_to_null을_서비스로_넘긴다() throws Exception {
        when(adminQueryService.listTrades(any(), any(PageQuery.class)))
                .thenReturn(new CursorPage<>(List.of(), null, false));

        mockMvc.perform(get("/api/admin/trades").param("range", "LAST_7_DAYS")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isOk());
        verify(adminQueryService).listTrades(eq(new AdminOrderFilter(DateRangePreset.LAST_7_DAYS.startDate(LocalDate.now(FixedClockTestConfig.FIXED)), null, null, null, null, null, null)), any(PageQuery.class));
    }

    @Test
    void listTrades_range와_from을_함께_주면_400() throws Exception {
        mockMvc.perform(get("/api/admin/trades").param("range", "LAST_7_DAYS").param("from", "2026-01-01")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void listTrades_from_to는_그대로_서비스로_넘긴다() throws Exception {
        when(adminQueryService.listTrades(any(), any(PageQuery.class)))
                .thenReturn(new CursorPage<>(List.of(), null, false));

        mockMvc.perform(get("/api/admin/trades").param("from", "2026-01-01").param("to", "2026-01-31")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isOk());
        verify(adminQueryService).listTrades(eq(new AdminOrderFilter(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31), null, null, null, null, null)), any(PageQuery.class));
    }

    @Test
    void correctManualFills_알수없는_매매방향은_400() throws Exception {
        String body = """
                {"userId":"%s","accountId":"%s","strategyId":"%s",
                 "fills":[{"tradeDate":"2026-07-01","direction":"HOLD","quantity":1,"price":10}]}
                """.formatted(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        mockMvc.perform(post("/api/admin/trades/manual-fills")
                        .with(csrf())
                        .with(authentication(adminToken(ADMIN_UUID)))
                        .contentType("application/json")
                        .content(body))
                .andExpect(status().isBadRequest());
        org.mockito.Mockito.verifyNoInteractions(adminTradeCorrection);
    }

    @Test
    void correctManualFills_체결_명세의_필수값이_없으면_400이고_서비스를_부르지_않는다() throws Exception {
        String body = """
                {"userId":"%s","accountId":"%s","strategyId":"%s",
                 "fills":[{"tradeDate":"2026-07-01","direction":"BUY","price":10}]}
                """.formatted(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        mockMvc.perform(post("/api/admin/trades/manual-fills")
                        .with(csrf())
                        .with(authentication(adminToken(ADMIN_UUID)))
                        .contentType("application/json")
                        .content(body))
                .andExpect(status().isBadRequest());
        org.mockito.Mockito.verifyNoInteractions(adminTradeCorrection);
    }
}
