package com.kista.api.ops.adapter.in.web;

import com.kista.api.ops.domain.model.PrivacyBaseCreateResult;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.platform.security.InternalTokenAuthFilter;
import com.kista.shared.platform.security.JwtAuthFilter;
import com.kista.shared.platform.security.SecurityConfig;
import com.kista.api.ops.domain.model.PrivacyTradeBaseResponse;
import com.kista.shared.platform.time.DateRangePreset;
import com.kista.shared.support.FixedClockTestConfig;
import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.PageQuery;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeConflictException;
import com.kista.api.ops.application.service.AdminPrivacyTradeService;
import com.kista.api.ops.application.service.AdminQueryService;
import com.kista.shared.platform.security.TokenBlacklistPort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static com.kista.shared.support.WebMvcTestSupport.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.kista.api.ops.adapter.out.persistence.audit.AppErrorLogStore;
import com.kista.api.app.RootSecurityPolicy;

@WebMvcTest(AdminPrivacyTradeController.class)
@Import({SecurityConfig.class, RootSecurityPolicy.class, JwtAuthFilter.class, InternalTokenAuthFilter.class, FixedClockTestConfig.class,
        com.kista.shared.platform.PlatformJsonConfig.class}) // 전역 JSON 설정(정수 칸 소수 거절) — 운영은 PlatformAutoConfiguration이 올린다
@Execution(ExecutionMode.SAME_THREAD)
class AdminPrivacyTradeControllerTest {

    @Autowired MockMvc mockMvc;
    @MockitoBean AppErrorLogStore appErrorLogStore;
    @MockitoBean JwtDecoder jwtDecoder;
    @MockitoBean TokenBlacklistPort tokenBlacklistPort; // JwtAuthFilter 블랙리스트 체크 의존성
    @MockitoBean AdminQueryService adminQueryService;
    @MockitoBean AdminPrivacyTradeService adminPrivacyTrade;

    private static final UUID ADMIN_UUID = UUID.fromString("00000000-0000-0000-0000-000000000002");

    private static PrivacyTradeBaseResponse listView(Boolean boundary, Boolean reset) {
        return new PrivacyTradeBaseResponse(UUID.randomUUID(), LocalDate.of(2026, 6, 10), "SOXL",
                new BigDecimal("28.50"), new BigDecimal("45.20"), new BigDecimal("27.80"), 120,
                List.of(new PrivacyTradeBaseResponse.OrderLine(UUID.randomUUID(), OrderDirection.BUY, OrderType.LOC, new BigDecimal("14.25"), 60)),
                boundary, reset);
    }

    @Test
    void listBases_admin_returns200_andCursorPageEnvelope() throws Exception {
        var view = listView(true, false);
        when(adminQueryService.listPrivacyBases(any(), any(), eq(false), any()))
                .thenReturn(new CursorPage<>(List.of(view), "next-token", true));

        mockMvc.perform(get("/api/admin/privacy-trade-bases")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].releaseDate").value("2026-06-10"))
                .andExpect(jsonPath("$.items[0].tradeDate").doesNotExist())
                .andExpect(jsonPath("$.items[0].ticker").value("SOXL"))
                .andExpect(jsonPath("$.items[0].orders[0].direction").value("BUY"))
                .andExpect(jsonPath("$.items[0].cash").value(-3262.30)) // 28.50 + 45.20 - 27.80*120
                .andExpect(jsonPath("$.items[0].cycleBoundary").value(true))
                .andExpect(jsonPath("$.items[0].yearlyReset").value(false))
                .andExpect(jsonPath("$.hasMore").value(true))
                .andExpect(jsonPath("$.nextCursor").value("next-token"));
    }

    @Test
    void listBases_params_arePassedToService() throws Exception {
        when(adminQueryService.listPrivacyBases(any(), any(), anyBoolean(), any()))
                .thenReturn(new CursorPage<>(List.of(), null, false));

        mockMvc.perform(get("/api/admin/privacy-trade-bases?range=LAST_90_DAYS&cursor=abc&size=20")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nextCursor").doesNotExist());
        verify(adminQueryService).listPrivacyBases(eq(DateRangePreset.LAST_90_DAYS.startDate(LocalDate.now(FixedClockTestConfig.FIXED))), isNull(), eq(false), eq(PageQuery.of("abc", 20)));

        mockMvc.perform(get("/api/admin/privacy-trade-bases?from=2026-01-01&to=2026-03-31&sinceYearlyReset=true")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isOk());
        verify(adminQueryService).listPrivacyBases(eq(LocalDate.of(2026, 1, 1)), eq(LocalDate.of(2026, 3, 31)), eq(true), eq(PageQuery.of(null, null)));
    }

    @Test
    void listBases_invalidRange_returns400() throws Exception {
        mockMvc.perform(get("/api/admin/privacy-trade-bases?range=30")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isBadRequest())
                // 바인딩 실패 문장에 내부 클래스명이 새지 않는다
                .andExpect(jsonPath("$.fieldErrors[0].field").value("range"))
                .andExpect(jsonPath("$.fieldErrors[0].detail").value("요청 값의 형식이 올바르지 않습니다."));
    }

    @Test
    void listBases_mutuallyExclusiveFilters_returns400() throws Exception {
        mockMvc.perform(get("/api/admin/privacy-trade-bases?range=ALL&sinceYearlyReset=true")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void listBases_range_ALL은_from_null로_넘긴다() throws Exception {
        when(adminQueryService.listPrivacyBases(any(), any(), anyBoolean(), any()))
                .thenReturn(new CursorPage<>(List.of(), null, false));
        mockMvc.perform(get("/api/admin/privacy-trade-bases?range=ALL")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isOk());
        verify(adminQueryService).listPrivacyBases(isNull(), isNull(), eq(false), any());
    }

    @Test
    void listSeries_admin_returnsItemsEnvelope() throws Exception {
        when(adminQueryService.listPrivacyBaseSeries()).thenReturn(List.of(listView(false, true)));

        mockMvc.perform(get("/api/admin/privacy-trade-bases/series")
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].yearlyReset").value(true))
                .andExpect(jsonPath("$.items[0].cycleBoundary").value(false))
                .andExpect(jsonPath("$.hasMore").doesNotExist());
    }

    @Test
    void createBase_신규저장이면_201을_반환한다() throws Exception {
        UUID id = UUID.randomUUID();
        var view = new PrivacyTradeBaseResponse(id, LocalDate.of(2026, 6, 10), "SOXL",
                new BigDecimal("28.50"), new BigDecimal("0"), null, 0, List.of());
        when(adminPrivacyTrade.createBase(eq(ADMIN_UUID), any()))
                .thenReturn(new PrivacyBaseCreateResult(view, true));

        mockMvc.perform(post("/api/admin/privacy-trade-bases")
                        .with(authentication(adminToken(ADMIN_UUID)))
                        .with(csrf())
                        .contentType("application/json")
                        .content("""
                            {"releaseDate":"2026-06-10","ticker":"SOXL","currentCycleStart":28.50,
                             "currentCycleRealizedPnl":0,"avgPrice":null,"holdings":0,"orders":[]}
                            """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(id.toString()));
    }

    @Test
    void createBase_기존동일데이터면_200을_반환한다() throws Exception {
        UUID id = UUID.randomUUID();
        var view = new PrivacyTradeBaseResponse(id, LocalDate.of(2026, 6, 10), "SOXL",
                new BigDecimal("28.50"), new BigDecimal("0"), null, 0, List.of());
        when(adminPrivacyTrade.createBase(eq(ADMIN_UUID), any()))
                .thenReturn(new PrivacyBaseCreateResult(view, false));

        mockMvc.perform(post("/api/admin/privacy-trade-bases")
                        .with(authentication(adminToken(ADMIN_UUID)))
                        .with(csrf())
                        .contentType("application/json")
                        .content("""
                            {"releaseDate":"2026-06-10","ticker":"SOXL","currentCycleStart":28.50,
                             "currentCycleRealizedPnl":0,"avgPrice":null,"holdings":0,"orders":[]}
                            """))
                .andExpect(status().isOk());
    }

    // 등록도 수정과 같은 하한(평단가·주문 가격·수량은 0보다 커야 함)을 요청 검증이 400으로 막는다
    @ParameterizedTest
    @CsvSource({"0, 14.25, 60, avgPrice", "27.80, 0, 60, orders[0].price", "27.80, 14.25, 0, orders[0].quantity"})
    void createBase_0이하_값이면_400이고_필드를_알려준다(String avgPrice, String price, int quantity, String field) throws Exception {
        String body = """
                {"releaseDate":"2026-06-10","ticker":"SOXL","currentCycleStart":28.50,"currentCycleRealizedPnl":0,
                 "avgPrice":%s,"holdings":120,"orders":[{"direction":"BUY","orderType":"LOC","price":%s,"quantity":%d}]}
                """.formatted(avgPrice, price, quantity);

        mockMvc.perform(post("/api/admin/privacy-trade-bases")
                        .with(authentication(adminToken(ADMIN_UUID))).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors[0].field").value(field));

        verifyNoInteractions(adminPrivacyTrade);
    }

    // 같은 (releaseDate, ticker)에 내용이 다른 데이터가 이미 있으면 trading-core가 PrivacyTradeConflictException을 던진다 —
    // PrivacyProblemDetails 기여가 409(title Conflict)로 변환한다.
    @Test
    void createBase_충돌하면_409를_반환한다() throws Exception {
        when(adminPrivacyTrade.createBase(eq(ADMIN_UUID), any()))
                .thenThrow(new PrivacyTradeConflictException("같은 날짜/종목에 내용이 다른 데이터가 존재합니다"));

        mockMvc.perform(post("/api/admin/privacy-trade-bases")
                        .with(authentication(adminToken(ADMIN_UUID)))
                        .with(csrf())
                        .contentType("application/json")
                        .content("""
                            {"releaseDate":"2026-06-10","ticker":"SOXL","currentCycleStart":28.50,
                             "currentCycleRealizedPnl":0,"avgPrice":null,"holdings":0,"orders":[]}
                            """))
                .andExpect(status().isConflict());
    }

    @Test
    void updateBase_요청을_위임하고_결과를_반환한다() throws Exception {
        UUID id = UUID.randomUUID();
        var view = new PrivacyTradeBaseResponse(id, LocalDate.of(2026, 6, 10), "SOXL",
                new BigDecimal("30.00"), new BigDecimal("5.00"), new BigDecimal("29.00"), 100, List.of());
        when(adminPrivacyTrade.updateBase(eq(ADMIN_UUID), eq(id), any())).thenReturn(view);

        mockMvc.perform(patch("/api/admin/privacy-trade-bases/{id}", id)
                        .with(authentication(adminToken(ADMIN_UUID)))
                        .with(csrf())
                        .contentType("application/json")
                        .content("""
                            {"currentCycleStart":30.00,"currentCycleRealizedPnl":5.00,"avgPrice":29.00,"holdings":100}
                            """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.holdings").value(100));
    }

    @Test
    void updateOrder_요청을_위임하고_결과를_반환한다() throws Exception {
        UUID baseId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        var view = new PrivacyTradeBaseResponse(baseId, LocalDate.of(2026, 6, 10), "SOXL",
                new BigDecimal("30.00"), new BigDecimal("5.00"), new BigDecimal("29.00"), 100, List.of());
        when(adminPrivacyTrade.updateOrder(eq(ADMIN_UUID), eq(baseId), eq(orderId), any())).thenReturn(view);

        mockMvc.perform(patch("/api/admin/privacy-trade-bases/{baseId}/orders/{orderId}", baseId, orderId)
                        .with(authentication(adminToken(ADMIN_UUID)))
                        .with(csrf())
                        .contentType("application/json")
                        .content("""
                            {"price":31.00,"quantity":15}
                            """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(baseId.toString()));
    }

    // 정수 칸(보유·주문 수량)에 소수가 오면 잘라 저장하지 않고 400
    @Test
    void 수량에_소수가_오면_400이고_서비스를_부르지_않는다() throws Exception {
        UUID baseId = UUID.randomUUID();

        mockMvc.perform(patch("/api/admin/privacy-trade-bases/{id}", baseId)
                        .with(authentication(adminToken(ADMIN_UUID)))
                        .with(csrf())
                        .contentType("application/json")
                        .content("""
                            {"currentCycleStart":30.00,"currentCycleRealizedPnl":5.00,"avgPrice":29.00,"holdings":100.5}
                            """))
                .andExpect(status().isBadRequest());
        mockMvc.perform(patch("/api/admin/privacy-trade-bases/{baseId}/orders/{orderId}", baseId, UUID.randomUUID())
                        .with(authentication(adminToken(ADMIN_UUID)))
                        .with(csrf())
                        .contentType("application/json")
                        .content("""
                            {"price":31.00,"quantity":2.5}
                            """))
                .andExpect(status().isBadRequest());

        org.mockito.Mockito.verifyNoInteractions(adminPrivacyTrade);
    }
}
