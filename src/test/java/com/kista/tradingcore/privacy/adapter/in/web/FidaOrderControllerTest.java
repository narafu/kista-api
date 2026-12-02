package com.kista.tradingcore.privacy.adapter.in.web;

import tools.jackson.databind.ObjectMapper;
import com.kista.shared.platform.security.InternalTokenAuthFilter;
import com.kista.shared.platform.security.JwtAuthFilter;
import com.kista.shared.platform.security.SecurityConfig;
import com.kista.shared.contract.privacy.FidaOrderRequest;
import com.kista.tradingcore.privacy.domain.model.FidaOrderCommand;
import com.kista.tradingcore.privacy.domain.model.FidaPlannedOrder;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeSaveResult;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.platform.security.TokenBlacklistPort;
import com.kista.tradingcore.privacy.application.service.PrivacyService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(FidaOrderController.class)
@Import({SecurityConfig.class, JwtAuthFilter.class, InternalTokenAuthFilter.class})
@TestPropertySource(properties = "internal.api.token=test-internal-token")
@Execution(ExecutionMode.SAME_THREAD)
class FidaOrderControllerTest {

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;

    @MockitoBean JwtDecoder jwtDecoder;
    @MockitoBean TokenBlacklistPort tokenBlacklistPort; // JwtAuthFilter 블랙리스트 체크 의존성
    @MockitoBean PrivacyService privacy;

    private static final String VALID_TOKEN = "test-internal-token";

    @Test
    void placeFidaOrder_returns_201_with_body() throws Exception {
        UUID masterId = UUID.randomUUID();
        FidaOrderCommand req = new FidaOrderCommand(
                LocalDate.now(), StrategyTicker.SOXL, new BigDecimal("500.00"),
                BigDecimal.ZERO, new BigDecimal("25.50"), 10, List.of());

        given(privacy.executeFidaOrder(any(FidaOrderRequest.class))).willReturn(new PrivacyTradeSaveResult(masterId, true));

        mockMvc.perform(post("/api/internal/fida-orders")
                        .header("X-Internal-Token", VALID_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(masterId.toString()))
                .andExpect(jsonPath("$.ticker").value("SOXL"))
                .andExpect(jsonPath("$.holdings").value(10));
    }

    @Test
    void placeFidaOrder_invalid_body_returns_400() throws Exception {
        mockMvc.perform(post("/api/internal/fida-orders")
                        .header("X-Internal-Token", VALID_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void placeFidaOrder_buy_with_null_quantity_returns_400() throws Exception {
        // BUY 주문에 quantity=null — "남은 전부"는 SELL 전용
        FidaPlannedOrder buyNullQuantity = new FidaPlannedOrder(
                OrderDirection.BUY, OrderType.LIMIT, null, new BigDecimal("22.00"));
        FidaOrderCommand req = new FidaOrderCommand(
                LocalDate.now(), StrategyTicker.SOXL, new BigDecimal("500.00"),
                BigDecimal.ZERO, new BigDecimal("25.50"), 10, List.of(buyNullQuantity));

        mockMvc.perform(post("/api/internal/fida-orders")
                        .header("X-Internal-Token", VALID_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isBadRequest());
    }

    @Test
    void placeFidaOrder_null_orders_returns_400_without_executing() throws Exception {
        // orders 누락 — 검증이 없으면 서비스의 orders().stream()에서 NPE로 500이 된다(cross-repo D절)
        FidaOrderCommand req = new FidaOrderCommand(
                LocalDate.now(), StrategyTicker.SOXL, new BigDecimal("500.00"),
                BigDecimal.ZERO, new BigDecimal("25.50"), 10, null);

        mockMvc.perform(post("/api/internal/fida-orders")
                        .header("X-Internal-Token", VALID_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(req)))
                .andExpect(status().isBadRequest());
        org.mockito.Mockito.verifyNoInteractions(privacy);
    }

    @Test
    void placeFidaOrder_order_element_missing_price_returns_400() throws Exception {
        // 주문 원소의 price 누락 — @Valid 없으면 검증이 안 내려가 DB NOT NULL 위반(500)이 된다
        String json = """
                {"releaseDate":"2026-01-02","ticker":"SOXL","currentCycleStart":500.00,
                 "currentCycleRealizedPnl":0,"avgPrice":25.5,"holdings":10,
                 "orders":[{"direction":"SELL","orderType":"LIMIT","quantity":3}]}""";

        mockMvc.perform(post("/api/internal/fida-orders")
                        .header("X-Internal-Token", VALID_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isBadRequest());
        org.mockito.Mockito.verifyNoInteractions(privacy);
    }

    @Test
    void placeFidaOrder_null_order_element_returns_400() throws Exception {
        // orders에 null 원소 — 교차 검증(isBuyQuantityValid)이 NPE로 500을 내지 않고 400이어야 한다
        String json = """
                {"releaseDate":"2026-01-02","ticker":"SOXL","currentCycleStart":500.00,
                 "currentCycleRealizedPnl":0,"avgPrice":25.5,"holdings":10,
                 "orders":[null]}""";

        mockMvc.perform(post("/api/internal/fida-orders")
                        .header("X-Internal-Token", VALID_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json))
                .andExpect(status().isBadRequest());
        org.mockito.Mockito.verifyNoInteractions(privacy);
    }

    @Test
    void placeFidaOrder_unauthenticated_returns_401() throws Exception {
        mockMvc.perform(post("/api/internal/fida-orders")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void 구버전_tradeDate_키로도_수신된다() throws Exception {
        // @JsonAlias("tradeDate") 하위호환 — 레거시 키로 전송해도 releaseDate로 역직렬화됨
        UUID masterId = UUID.randomUUID();
        FidaOrderCommand req = new FidaOrderCommand(
                LocalDate.now(), StrategyTicker.SOXL, new BigDecimal("500.00"),
                BigDecimal.ZERO, new BigDecimal("25.50"), 10, List.of());

        given(privacy.executeFidaOrder(any(FidaOrderRequest.class))).willReturn(new PrivacyTradeSaveResult(masterId, true));

        // releaseDate 키를 tradeDate 키로 바꿔 레거시 FIDA 송신 시뮬레이션
        String jsonWithLegacyKey = objectMapper.writeValueAsString(req)
                .replace("\"releaseDate\"", "\"tradeDate\"");

        mockMvc.perform(post("/api/internal/fida-orders")
                        .header("X-Internal-Token", VALID_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(jsonWithLegacyKey))
                .andExpect(status().isCreated());
    }
}
