package com.kista.tradingcore.trading.adapter.in.web;

import com.kista.tradingcore.trading.application.port.output.OrderPort;
import com.kista.tradingcore.trading.application.port.output.StrategyPort;
import com.kista.shared.platform.security.InternalTokenAuthFilter;
import com.kista.shared.platform.security.JwtAuthFilter;
import com.kista.shared.platform.security.SecurityConfig;
import com.kista.shared.platform.security.TokenBlacklistPort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import com.kista.tradingcore.trading.domain.model.AdminOrderPageQuery;
import java.time.LocalDate;
import java.util.List;

import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(TradingInternalQueryController.class)
@Import({SecurityConfig.class, JwtAuthFilter.class, InternalTokenAuthFilter.class})
@TestPropertySource(properties = "internal.api.token=test-internal-token")
@Execution(ExecutionMode.SAME_THREAD)
class TradingInternalQueryControllerTest {

    @Autowired MockMvc mockMvc;

    @MockitoBean JwtDecoder jwtDecoder;
    @MockitoBean TokenBlacklistPort tokenBlacklistPort; // JwtAuthFilter 블랙리스트 체크 의존성
    @MockitoBean OrderPort orderPort;
    @MockitoBean StrategyPort strategyPort;

    private static final String VALID_TOKEN = "test-internal-token";

    @Test
    void listOrders_인증없이_요청하면_401() throws Exception {
        mockMvc.perform(get("/api/internal/trading/orders")
                        .param("from", "2026-01-01").param("to", "2026-01-31"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void listOrders_인증되면_200() throws Exception {
        given(orderPort.findPageForAdmin(new AdminOrderPageQuery(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 1, 31), null, null, null, null, null, null))).willReturn(List.of());

        mockMvc.perform(get("/api/internal/trading/orders")
                        .header("X-Internal-Token", VALID_TOKEN)
                        .param("from", "2026-01-01").param("to", "2026-01-31"))
                .andExpect(status().isOk());
    }

    @Test
    void listOrders_필터_커서_limit을_조회_조건으로_넘긴다() throws Exception {
        java.util.UUID userId = java.util.UUID.randomUUID();
        java.util.UUID cursorId = java.util.UUID.randomUUID();
        given(orderPort.findPageForAdmin(new AdminOrderPageQuery(null, null, userId, null, null, LocalDate.of(2026, 1, 5), cursorId, 51)))
                .willReturn(List.of());

        mockMvc.perform(get("/api/internal/trading/orders")
                        .header("X-Internal-Token", VALID_TOKEN)
                        .param("userId", userId.toString()).param("cursorDate", "2026-01-05")
                        .param("cursorId", cursorId.toString()).param("limit", "51"))
                .andExpect(status().isOk());
    }
}
