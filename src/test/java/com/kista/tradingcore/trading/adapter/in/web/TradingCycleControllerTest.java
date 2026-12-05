package com.kista.tradingcore.trading.adapter.in.web;

import com.kista.shared.platform.time.DateRangePreset;
import com.kista.tradingcore.trading.domain.model.StrategyValidation;
import com.kista.shared.support.FixedClockTestConfig;
import org.springframework.context.annotation.Import;
import com.kista.shared.kernel.DcaFrequency;
import com.kista.shared.kernel.DcaIndicator;
import com.kista.shared.kernel.DcaOperator;
import com.kista.tradingcore.matching.domain.model.DcaCondition;
import com.kista.shared.kernel.DcaSkipReason;
import com.kista.tradingcore.trading.application.service.DcaExecutionQueryService;
import com.kista.tradingcore.trading.domain.model.DcaExecution;
import com.kista.tradingcore.trading.domain.model.DcaExecutionFilter;
import com.kista.tradingcore.trading.domain.model.DcaExecutionRow;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.OrderType;
import com.kista.shared.kernel.DcaShortfallPolicy;
import com.kista.shared.kernel.DcaSizingType;
import com.kista.tradingcore.matching.domain.model.DcaRule;
import com.kista.tradingcore.matching.domain.model.DcaSizing;
import com.kista.tradingcore.matching.domain.model.DcaStrategyConfig;
import com.kista.tradingcore.support.TradingFixtures;
import com.kista.tradingcore.trading.domain.model.DcaSummary;
import org.mockito.ArgumentCaptor;
import static org.assertj.core.api.Assertions.assertThat;
import com.kista.tradingcore.trading.domain.model.CancelResult;
import com.kista.tradingcore.trading.domain.model.OrderStatus;
import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.KeysetCursor;
import com.kista.shared.platform.page.PageQuery;
import com.kista.tradingcore.trading.domain.model.Order;
import com.kista.tradingcore.trading.domain.model.StrategyOrderFilter;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyDetail;
import com.kista.tradingcore.trading.domain.model.RegisterStrategyCommand;
import com.kista.tradingcore.trading.domain.model.StrategySeedPreview;
import com.kista.tradingcore.trading.application.service.StrategyService;
import com.kista.tradingcore.trading.application.service.TradingExecutionFacade;
import com.kista.tradingcore.trading.application.service.DcaConfigService;
import com.kista.tradingcore.trading.application.service.CapitalLedgerService;
import com.kista.tradingcore.trading.application.service.CapitalWithdrawalService;
import com.kista.tradingcore.trading.domain.model.WithdrawCapitalCommand;
import com.kista.tradingcore.trading.application.service.VrReconfigureService;
import com.kista.tradingcore.trading.domain.model.InjectCapitalCommand;
import com.kista.tradingcore.trading.domain.model.VrSummary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;

import static com.kista.shared.support.WebMvcTestSupport.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.kista.shared.kernel.StrategyType;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.trading.domain.model.StrategyCycleSeedType;

@Import(FixedClockTestConfig.class)
@WebMvcTest(TradingCycleController.class)
@Execution(ExecutionMode.SAME_THREAD)
class TradingCycleControllerTest {

    @Autowired MockMvc mockMvc;

    @MockitoBean StrategyService tradingCycle;
    @MockitoBean TradingExecutionFacade tradingExecution;
    @MockitoBean VrReconfigureService vrReconfigure;
    @MockitoBean CapitalLedgerService injectCapital;
    @MockitoBean CapitalWithdrawalService withdrawCapital;
    @MockitoBean DcaConfigService dcaConfig;
    @MockitoBean DcaExecutionQueryService dcaExecutionQueryService;

    private static final UUID CYCLE_ID   = UUID.fromString("00000000-0000-0000-0000-000000000010");
    private static final UUID USER_ID    = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final UUID ACCOUNT_ID = UUID.fromString("00000000-0000-0000-0000-000000000020");

    @Test
    void archive_returns_204() throws Exception {
        mockMvc.perform(patch("/api/trading-cycles/{id}/archive", CYCLE_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID))))
                .andExpect(status().isNoContent());

        verify(tradingCycle).archive(CYCLE_ID, USER_ID);
    }

    @Test
    void cancelExecute_success_returnsCancelResult() throws Exception {
        when(tradingExecution.cancelByCycle(any(), any()))
                .thenReturn(new CancelResult(2, 1));

        mockMvc.perform(delete("/api/trading-cycles/{id}/execute", CYCLE_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.cancelledCount").value(2))
                .andExpect(jsonPath("$.failedCount").value(1));
    }

    @Test
    void cancelExecute_notOwner_returns403() throws Exception {
        doThrow(new SecurityException("소유권 불일치"))
                .when(tradingExecution).cancelByCycle(any(), any());

        mockMvc.perform(delete("/api/trading-cycles/{id}/execute", CYCLE_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID))))
                .andExpect(status().isForbidden());
    }

    @Test
    void cancelExecute_notFound_returns404() throws Exception {
        doThrow(new NoSuchElementException("사이클 없음"))
                .when(tradingExecution).cancelByCycle(any(), any());

        mockMvc.perform(delete("/api/trading-cycles/{id}/execute", CYCLE_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID))))
                .andExpect(status().isNotFound());
    }

    @Test
    void strategyHistory_returns_page_with_date_params() throws Exception {
        when(tradingCycle.getByStrategy(eq(CYCLE_ID), any(), any(), any(), any(PageQuery.class)))
                .thenReturn(new CursorPage<>(List.of(), null, false));

        mockMvc.perform(get("/api/trading-cycles/{id}/history", CYCLE_ID)
                        .param("from", "2024-01-01").param("to", "2024-12-31")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray())
                .andExpect(jsonPath("$.hasMore").value(false));
    }

    @Test
    void strategyHistory_returns_page_without_date_params() throws Exception {
        when(tradingCycle.getByStrategy(eq(CYCLE_ID), any(), isNull(), isNull(), eq(PageQuery.of(null, null))))
                .thenReturn(new CursorPage<>(List.of(), null, false));

        mockMvc.perform(get("/api/trading-cycles/{id}/history", CYCLE_ID)
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray());
    }

    @Test
    void update_withSeed_returns200WithUpdatedInitialDeposit() throws Exception {
        Strategy strategy = new Strategy(CYCLE_ID, UUID.randomUUID(), StrategyType.INFINITE,
                StrategyStatus.ACTIVE, StrategyTicker.SOXL, StrategyCycleSeedType.NONE);
        StrategyDetail detail = new StrategyDetail(strategy, new BigDecimal("5000.00"), LocalDate.now(), 20, false, null, 0, null, null, true, null, null);
        when(tradingCycle.update(eq(CYCLE_ID), any(), any())).thenReturn(detail);

        mockMvc.perform(put("/api/trading-cycles/{id}", CYCLE_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"type":"INFINITE","cycleSeedType":"NONE","initialDeposit":5000.00}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.initialDeposit").value(5000.00));
    }

    @Test
    void update_seedBelowPurchaseAmount_returns400() throws Exception {
        doThrow(new IllegalArgumentException("시드는 이미 매수한 금액보다 적을 수 없습니다"))
                .when(tradingCycle).update(eq(CYCLE_ID), any(), any());

        mockMvc.perform(put("/api/trading-cycles/{id}", CYCLE_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"type":"INFINITE","cycleSeedType":"NONE","initialDeposit":100.00}
                                """))
                .andExpect(status().isBadRequest());
    }

    @Test
    void listMine_returns200_with_strategy_list() throws Exception {
        StrategyDetail detail = new StrategyDetail(
                new Strategy(
                        CYCLE_ID, UUID.randomUUID(),
                        com.kista.shared.kernel.StrategyType.INFINITE,
                        com.kista.tradingcore.trading.domain.model.StrategyStatus.ACTIVE,
                        com.kista.shared.kernel.StrategyTicker.SOXL,
                        com.kista.tradingcore.trading.domain.model.StrategyCycleSeedType.NONE),
                new java.math.BigDecimal("1000"), LocalDate.now(), 20, false, null, 0, null, null, true, null, null);
        when(tradingCycle.listByUserId(USER_ID, false)).thenReturn(List.of(detail));

        mockMvc.perform(get("/api/trading-cycles").with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(CYCLE_ID.toString()))
                .andExpect(jsonPath("$.items[0].status").value("ACTIVE"));
    }

    @Test
    void listMine_passes_includeArchived() throws Exception {
        when(tradingCycle.listByUserId(any(), anyBoolean())).thenReturn(List.of());

        mockMvc.perform(get("/api/trading-cycles").with(authentication(userToken(USER_ID)))).andExpect(status().isOk());
        mockMvc.perform(get("/api/trading-cycles?includeArchived=true").with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk());

        verify(tradingCycle).listByUserId(USER_ID, false);
        verify(tradingCycle).listByUserId(USER_ID, true);
    }

    @Test
    void listMine_anonymous_returns401() throws Exception {
        mockMvc.perform(get("/api/trading-cycles"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void strategyHistory_returns_nextCursor_and_passes_cursor_to_service() throws Exception {
        String cursor = KeysetCursor.encode("2024-06-01T00:00:00Z", UUID.randomUUID().toString());
        when(tradingCycle.getByStrategy(eq(CYCLE_ID), any(), any(), any(), any(PageQuery.class)))
                .thenReturn(new CursorPage<>(List.of(), cursor, true));

        mockMvc.perform(get("/api/trading-cycles/{id}/history", CYCLE_ID)
                        .param("cursor", cursor).param("size", "10")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasMore").value(true))
                .andExpect(jsonPath("$.nextCursor").value(cursor));

        ArgumentCaptor<PageQuery> captor = ArgumentCaptor.forClass(PageQuery.class);
        verify(tradingCycle).getByStrategy(eq(CYCLE_ID), any(), any(), any(), captor.capture());
        assertThat(captor.getValue()).isEqualTo(new PageQuery(cursor, 10));
    }

    @Test
    void strategyHistory_invalid_cursor_returns_400() throws Exception {
        when(tradingCycle.getByStrategy(eq(CYCLE_ID), any(), any(), any(), any(PageQuery.class)))
                .thenThrow(new IllegalArgumentException("커서가 올바르지 않습니다."));

        mockMvc.perform(get("/api/trading-cycles/{id}/history", CYCLE_ID)
                        .param("cursor", "!!!")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void strategyOrders_returns_envelope_and_passes_filters_and_cursor() throws Exception {
        UUID orderId = UUID.fromString("00000000-0000-0000-0000-0000000000a1");
        Order order = new Order(orderId, ACCOUNT_ID, UUID.randomUUID(), LocalDate.of(2026, 11, 20), StrategyTicker.SOXL,
                OrderType.LOC, com.kista.shared.kernel.OrderTiming.AT_CLOSE, OrderDirection.BUY,
                new BigDecimal("3"), new BigDecimal("10.00"), OrderStatus.FILLED, null, new BigDecimal("3"), new BigDecimal("10.00"));
        String next = KeysetCursor.encode("2026-11-20", orderId.toString());
        when(tradingCycle.getOrdersByStrategy(eq(CYCLE_ID), any(), any(StrategyOrderFilter.class), any(PageQuery.class)))
                .thenReturn(new CursorPage<>(List.of(order), next, true));

        mockMvc.perform(get("/api/trading-cycles/{id}/orders", CYCLE_ID)
                        .param("from", "2026-11-01").param("direction", "BUY").param("orderType", "LOC")
                        .param("status", "FILLED").param("cursor", next).param("size", "1")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(orderId.toString()))
                .andExpect(jsonPath("$.items[0].tradeDate").value("2026-11-20"))
                .andExpect(jsonPath("$.items[0].status").value("FILLED"))
                .andExpect(jsonPath("$.hasMore").value(true))
                .andExpect(jsonPath("$.nextCursor").value(next))
                .andExpect(jsonPath("$.orders").doesNotExist());

        ArgumentCaptor<StrategyOrderFilter> filter = ArgumentCaptor.forClass(StrategyOrderFilter.class);
        ArgumentCaptor<PageQuery> page = ArgumentCaptor.forClass(PageQuery.class);
        verify(tradingCycle).getOrdersByStrategy(eq(CYCLE_ID), any(), filter.capture(), page.capture());
        assertThat(filter.getValue()).isEqualTo(new StrategyOrderFilter(
                LocalDate.of(2026, 11, 1), null, OrderDirection.BUY, OrderType.LOC, OrderStatus.FILLED));
        assertThat(page.getValue()).isEqualTo(new PageQuery(next, 1));
    }

    @Test
    void strategyOrders_without_params_has_no_server_defaults() throws Exception {
        when(tradingCycle.getOrdersByStrategy(eq(CYCLE_ID), any(), any(StrategyOrderFilter.class), any(PageQuery.class)))
                .thenReturn(new CursorPage<>(List.of(), null, false));

        mockMvc.perform(get("/api/trading-cycles/{id}/orders", CYCLE_ID).with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isEmpty())
                .andExpect(jsonPath("$.hasMore").value(false))
                .andExpect(jsonPath("$.nextCursor").doesNotExist());

        verify(tradingCycle).getOrdersByStrategy(CYCLE_ID, USER_ID, new StrategyOrderFilter(null, null, null, null, null),
                PageQuery.of(null, null));
    }

    @Test
    void strategyOrders_invalid_enum_filter_returns_400() throws Exception {
        mockMvc.perform(get("/api/trading-cycles/{id}/orders", CYCLE_ID).param("status", "NOPE")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void strategyOrders_invalid_cursor_returns_400() throws Exception {
        when(tradingCycle.getOrdersByStrategy(eq(CYCLE_ID), any(), any(StrategyOrderFilter.class), any(PageQuery.class)))
                .thenThrow(new IllegalArgumentException("커서가 올바르지 않습니다."));

        mockMvc.perform(get("/api/trading-cycles/{id}/orders", CYCLE_ID).param("cursor", "!!!")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void listByAccount_returns_items_envelope() throws Exception {
        when(tradingCycle.listByAccountId(eq(ACCOUNT_ID), any())).thenReturn(List.of());

        mockMvc.perform(get("/api/accounts/{accountId}/trading-cycles", ACCOUNT_ID)
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray());
    }

    @Test
    void previewBatch_returns200_withMapKeyedByStrategyId() throws Exception {
        UUID strategyId = UUID.fromString("00000000-0000-0000-0000-000000000030");
        var preview = new com.kista.tradingcore.trading.domain.model.NextOrdersPreview(
                java.time.LocalDate.of(2026, 1, 5), null, List.of(),
                null, List.of(), BigDecimal.ZERO, null, null, null, false);
        when(tradingExecution.previewBatch(eq(ACCOUNT_ID), any()))
                .thenReturn(java.util.Map.of(strategyId, preview));

        mockMvc.perform(get("/api/accounts/{accountId}/trading-cycles/previews", ACCOUNT_ID)
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$['" + strategyId + "'].tradeDate").value("2026-01-05"))
                .andExpect(jsonPath("$['" + strategyId + "'].skipReason").doesNotExist());
    }

    @Test
    void previewBatch_anonymous_returns401() throws Exception {
        mockMvc.perform(get("/api/accounts/{accountId}/trading-cycles/previews", ACCOUNT_ID))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void seedPreview_returns200_with_minSeed() throws Exception {
        var preview = new StrategySeedPreview("SOXL", new BigDecimal("30.00"), new BigDecimal("1320.00"), null, new BigDecimal("500"));
        when(tradingCycle.strategySeedPreview(eq(ACCOUNT_ID), any(),
                eq(StrategyType.INFINITE), eq(StrategyTicker.SOXL), eq(20)))
                .thenReturn(preview);

        mockMvc.perform(get("/api/accounts/{accountId}/strategy-seed-preview", ACCOUNT_ID)
                        .param("type", "INFINITE").param("ticker", "SOXL").param("divisionCount", "20")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.minSeed").value(1320.00))
                .andExpect(jsonPath("$.basePrice").value(30.00))
                .andExpect(jsonPath("$.skipReason").doesNotExist())
                .andExpect(jsonPath("$.availableCash").value(500));
    }

    @Test
    void seedPreview_anonymous_returns401() throws Exception {
        mockMvc.perform(get("/api/accounts/{accountId}/strategy-seed-preview", ACCOUNT_ID)
                        .param("type", "INFINITE").param("ticker", "SOXL").param("divisionCount", "20"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void register_vr_returns201_withVrField() throws Exception {
        // VR 전략 등록 201 응답 + vr 필드 포함 검증
        UUID newId = UUID.randomUUID();
        Strategy vrStrategy = new Strategy(
                newId, ACCOUNT_ID, StrategyType.VR, StrategyStatus.ACTIVE,
                StrategyTicker.TQQQ, StrategyCycleSeedType.NONE);
        VrSummary vrSummary = new VrSummary(
                new BigDecimal("3000"), new BigDecimal("15.00"), 4, 0,
                new BigDecimal("1000.00"), new BigDecimal("2000.00"), new BigDecimal("0.75"), 10,
                10, 52, 26, 10,
                new BigDecimal("0.75"), 52, 26, new BigDecimal("0.75"), null);
        StrategyDetail detail = new StrategyDetail(vrStrategy, new BigDecimal("2000"), LocalDate.now(), null, false, null, 0, vrSummary, null, true, null, null);
        when(tradingCycle.register(any(), eq(ACCOUNT_ID), any())).thenReturn(detail);

        mockMvc.perform(post("/api/accounts/{accountId}/trading-cycles", ACCOUNT_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "type": "VR",
                                  "initialDeposit": 2000.00,
                                  "intervalWeeks": 4,
                                  "bandWidth": 15.00,
                                  "recurringAmount": 0
                                }
                                """))
                .andExpect(status().isCreated())         // 201
                .andExpect(header().string("Location", "/api/trading-cycles/" + newId))
                .andExpect(jsonPath("$.type").value("VR"))
                .andExpect(jsonPath("$.divisionCount").value((Integer) null))  // VR은 divisionCount=null
                .andExpect(jsonPath("$.vr").exists())
                .andExpect(jsonPath("$.vr.poolLimit").value(1000.00))
                .andExpect(jsonPath("$.vr.poolLimitRate").value(0.75))
                .andExpect(jsonPath("$.vr.intervalWeeks").value(4))
                .andExpect(jsonPath("$.todayOpenBatchMissed").isBoolean()); // 등록 응답에만 실림 (값은 등록 시각 의존)
    }

    @Test
    void register_omittedDivisionCount_passesNullToResolver() throws Exception {
        Strategy strategy = new Strategy(UUID.randomUUID(), ACCOUNT_ID, StrategyType.INFINITE,
                StrategyStatus.ACTIVE, StrategyTicker.SOXL, StrategyCycleSeedType.NONE);
        StrategyDetail detail = new StrategyDetail(strategy, BigDecimal.ZERO, LocalDate.now(), 30, false, 0.0, 0, null, null, true, null, null);
        when(tradingCycle.register(any(), eq(ACCOUNT_ID), any())).thenReturn(detail);

        mockMvc.perform(post("/api/accounts/{accountId}/trading-cycles", ACCOUNT_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"type":"INFINITE","ticker":"SOXL"}
                                """))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.divisionCount").value(30));

        verify(tradingCycle).register(eq(USER_ID), eq(ACCOUNT_ID),
                argThat((RegisterStrategyCommand command) -> command.divisionCount() == null));
    }

    @Test
    void reconfigureVr_success_returns200WithUpdatedVrField() throws Exception {
        // VR 전략 운영 중 재설정 — PUT /api/trading-cycles/{id}/vr-config 200 케이스
        Strategy vrStrategy = new Strategy(CYCLE_ID, ACCOUNT_ID, StrategyType.VR, StrategyStatus.ACTIVE,
                StrategyTicker.TQQQ, StrategyCycleSeedType.NONE);
        VrSummary vrSummary = new VrSummary(
                new BigDecimal("3000"), new BigDecimal("20.00"), 8, 0,
                new BigDecimal("1500.00"), new BigDecimal("2000.00"), new BigDecimal("0.75"), 12,
                12, 52, 26, 20,
                new BigDecimal("0.75"), 52, 26, new BigDecimal("0.50"), LocalDate.of(2026, 12, 24));
        StrategyDetail detail = new StrategyDetail(vrStrategy, new BigDecimal("2000"), LocalDate.now(), null, false, null, 0, vrSummary, null, true, null, null);
        when(tradingCycle.getById(eq(CYCLE_ID), any())).thenReturn(detail);

        mockMvc.perform(put("/api/trading-cycles/{id}/vr-config", CYCLE_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "bandWidth": 20.00,
                                  "intervalWeeks": 8,
                                  "gMax": 20
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.vr.bandWidth").value(20.00))
                .andExpect(jsonPath("$.vr.intervalWeeks").value(8))
                .andExpect(jsonPath("$.vr.gMax").value(20))
                .andExpect(jsonPath("$.vr.nextRolloverDate").value("2026-12-24"));
    }

    @Test
    void reconfigureVr_anonymous_returns401() throws Exception {
        mockMvc.perform(put("/api/trading-cycles/{id}/vr-config", CYCLE_ID)
                        .with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void reconfigureVr_negativeInjectShares_returns400() throws Exception {
        // @Valid — 음수 주입 수량은 서비스 도달 전 거부
        mockMvc.perform(put("/api/trading-cycles/{id}/vr-config", CYCLE_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"injectShares\": -1}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(vrReconfigure);
    }

    @Test
    void injectCapital_success_returns200() throws Exception {
        Strategy strategy = new Strategy(CYCLE_ID, ACCOUNT_ID, StrategyType.PRIVACY, StrategyStatus.ACTIVE,
                StrategyTicker.SOXL, StrategyCycleSeedType.NONE);
        when(tradingCycle.getById(eq(CYCLE_ID), any())).thenReturn(
                new StrategyDetail(strategy, new BigDecimal("2000"), LocalDate.now(), null, false, null, 0, null, null, true, null, null));

        mockMvc.perform(post("/api/trading-cycles/{id}/capital-injection", CYCLE_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"depositAmount\": 500.00, \"shares\": 10, \"sharePrice\": 45.50}"))
                .andExpect(status().isOk());
        verify(injectCapital).inject(eq(CYCLE_ID), eq(USER_ID),
                eq(new InjectCapitalCommand(new BigDecimal("500.00"), 10, new BigDecimal("45.50"))));
    }

    @Test
    void injectCapital_negativeDeposit_returns400() throws Exception {
        mockMvc.perform(post("/api/trading-cycles/{id}/capital-injection", CYCLE_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"depositAmount\": -1}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(injectCapital);
    }

    @Test
    void withdrawCapital_success_returns200() throws Exception {
        Strategy strategy = new Strategy(CYCLE_ID, ACCOUNT_ID, StrategyType.INFINITE, StrategyStatus.ACTIVE,
                StrategyTicker.SOXL, StrategyCycleSeedType.NONE);
        when(tradingCycle.getById(eq(CYCLE_ID), any())).thenReturn(
                new StrategyDetail(strategy, new BigDecimal("1500"), LocalDate.now(), 20, false, null, 0, null, null, true, new BigDecimal("1000.00"), new BigDecimal("25.1234")));

        mockMvc.perform(post("/api/trading-cycles/{id}/capital-withdrawal", CYCLE_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\": 500.00}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ledgerDeposit").value(1000.00))
                .andExpect(jsonPath("$.avgPrice").value(25.1234));
        verify(withdrawCapital).withdraw(eq(CYCLE_ID), eq(USER_ID), eq(new WithdrawCapitalCommand(new BigDecimal("500.00"))));
    }

    @Test
    void capital_tooManyDecimals_returns400() throws Exception {
        mockMvc.perform(post("/api/trading-cycles/{id}/capital-withdrawal", CYCLE_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"amount\": 1.234}"))
                .andExpect(status().isBadRequest());
        mockMvc.perform(post("/api/trading-cycles/{id}/capital-injection", CYCLE_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"depositAmount\": 0.004}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(withdrawCapital, injectCapital);
    }

    @Test
    void withdrawCapital_negativeOrMissingAmount_returns400() throws Exception {
        for (String body : new String[]{"{\"amount\": -1}", "{}"}) {
            mockMvc.perform(post("/api/trading-cycles/{id}/capital-withdrawal", CYCLE_ID)
                            .with(csrf()).with(authentication(userToken(USER_ID)))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(body))
                    .andExpect(status().isBadRequest());
        }
        verifyNoInteractions(withdrawCapital);
    }

    private static final String KEY = "11111111-1111-1111-1111-111111111111";

    // 요청 JSON의 규칙 1개(ruleKey 없음)와 짝인 도메인 설정
    private static final DcaStrategyConfig DCA_CONFIG = TradingFixtures.dcaConfig(
            new DcaRule(null, OrderDirection.BUY, DcaFrequency.MONTHLY, null, null, OrderType.MOC,
                    new DcaSizing(DcaSizingType.AMOUNT, new BigDecimal("300"), null), DcaShortfallPolicy.REJECT, List.of()));

    private static final String RULE_JSON = """
            {"ruleKey":null,"direction":"BUY","frequency":"MONTHLY","dayOfWeek":null,"dayOfMonth":null,
             "orderType":"MOC","sizing":{"type":"AMOUNT","amount":300,"percent":null},
             "shortfall":"REJECT","conditions":%s}""";

    private static String dcaBody(String conditions) {
        return "{\"type\":\"DCA\",\"ticker\":\"UPRO\",\"dca\":{\"rules\":[" + RULE_JSON.formatted(conditions) + "]}}";
    }

    private static String configBody(String conditions) {
        return "{\"rules\":[" + RULE_JSON.formatted(conditions) + "]}";
    }

    private StrategyDetail dcaDetail(DcaRule rule) {
        Strategy strategy = new Strategy(CYCLE_ID, ACCOUNT_ID, StrategyType.DCA,
                StrategyStatus.ACTIVE, StrategyTicker.UPRO, StrategyCycleSeedType.NONE);
        return new StrategyDetail(strategy, BigDecimal.ZERO, LocalDate.of(2026, 10, 20), null, false, null, 0, null,
                new DcaSummary(List.of(new DcaSummary.RuleSummary(rule,
                        LocalDate.of(2026, 10, 30), LocalDate.of(2026, 10, 31), null)), new BigDecimal("2.5"), new BigDecimal("80.00")), true, null, null);
    }

    private StrategyDetail dcaDetail() {
        return dcaDetail(DCA_CONFIG.rules().getFirst().withRuleKey(KEY));
    }

    @Test
    void get_returnsSingleCycle() throws Exception {
        // 등록 201 Location(/api/trading-cycles/{id})이 가리키는 단건 조회
        when(tradingCycle.getById(CYCLE_ID, USER_ID)).thenReturn(dcaDetail());

        mockMvc.perform(get("/api/trading-cycles/{id}", CYCLE_ID).with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(CYCLE_ID.toString()))
                .andExpect(jsonPath("$.type").value("DCA"));
    }

    @Test
    void register_dca_mapsDcaBodyToCommandAndReturnsDcaBlock() throws Exception {
        when(tradingCycle.register(any(), any(), any())).thenReturn(dcaDetail());

        mockMvc.perform(post("/api/accounts/{accountId}/trading-cycles", ACCOUNT_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(dcaBody("[]")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.type").value("DCA"))
                .andExpect(jsonPath("$.dca.rules[0].ruleKey").value(KEY))
                .andExpect(jsonPath("$.dca.rules[0].frequency").value("MONTHLY"))
                .andExpect(jsonPath("$.dca.rules[0].sizing.type").value("AMOUNT"))
                .andExpect(jsonPath("$.dca.rules[0].sizing.amount").value(300))
                .andExpect(jsonPath("$.dca.rules[0].shortfall").value("REJECT"))
                .andExpect(jsonPath("$.dca.rules[0].conditions").isEmpty())
                .andExpect(jsonPath("$.dca.rules[0].nextExecution.usSessionDate").value("2026-10-30"))
                .andExpect(jsonPath("$.dca.rules[0].nextExecution.kstTradeDate").value("2026-10-31"))
                .andExpect(jsonPath("$.dca.rules[0].lastExecution").doesNotExist())
                .andExpect(jsonPath("$.dca.currentHoldings").value(2.5))
                .andExpect(jsonPath("$.dca.avgPrice").value(80.00))
                .andExpect(jsonPath("$.todayOpenBatchMissed").value(false));
        ArgumentCaptor<RegisterStrategyCommand> captor = ArgumentCaptor.forClass(RegisterStrategyCommand.class);
        verify(tradingCycle).register(any(), any(), captor.capture());
        assertThat(captor.getValue().dca()).isEqualTo(DCA_CONFIG);
    }

    @Test
    void register_duplicateTicker_returns409WithUserDetail() throws Exception {
        when(tradingCycle.register(any(), any(), any()))
                .thenThrow(new com.kista.tradingcore.trading.domain.model.DuplicateStrategyTickerException());

        mockMvc.perform(post("/api/accounts/{accountId}/trading-cycles", ACCOUNT_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(dcaBody("[]")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.detail").value("같은 계좌에 이미 해당 종목 전략이 있습니다."));
    }

    @Test
    void 구_단일규칙_필드만_보내면_400() throws Exception {
        mockMvc.perform(post("/api/accounts/{accountId}/trading-cycles", ACCOUNT_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"type":"DCA","ticker":"UPRO","dca":{"direction":"BUY","amount":300,
                                 "orderType":"MOC","frequency":"MONTHLY","conditions":[]}}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("DCA 규칙은 필수입니다."));
        mockMvc.perform(put("/api/trading-cycles/{id}/dca-config", CYCLE_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"direction":"BUY","amount":300,"orderType":"MOC","frequency":"MONTHLY"}
                                """))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(tradingCycle);
        verify(dcaConfig, never()).updateConfig(any(), any(), any());
    }

    @Test
    void register_dca_missingSizing_is_400() throws Exception {
        mockMvc.perform(post("/api/accounts/{accountId}/trading-cycles", ACCOUNT_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(dcaBody("[]").replace("\"sizing\":{\"type\":\"AMOUNT\",\"amount\":300,\"percent\":null},", "")))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(tradingCycle);
    }

    @Test
    void register_dca_buyHoldingPercent_is_400() throws Exception {
        mockMvc.perform(post("/api/accounts/{accountId}/trading-cycles", ACCOUNT_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(dcaBody("[]").replace("{\"type\":\"AMOUNT\",\"amount\":300,\"percent\":null}",
                                "{\"type\":\"HOLDING_PERCENT\",\"amount\":null,\"percent\":50}")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void register_dca_with_conditions_passes_typed_conditions() throws Exception {
        when(tradingCycle.register(any(), any(), any())).thenReturn(dcaDetail());

        mockMvc.perform(post("/api/accounts/{accountId}/trading-cycles", ACCOUNT_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(dcaBody("[{\"indicator\":\"RSI\",\"operator\":\"LTE\",\"threshold\":35},"
                                + "{\"indicator\":\"SMA\",\"operator\":\"LT\",\"smaPeriod\":200}]")))
                .andExpect(status().isCreated());
        ArgumentCaptor<RegisterStrategyCommand> captor = ArgumentCaptor.forClass(RegisterStrategyCommand.class);
        verify(tradingCycle).register(any(), any(), captor.capture());
        assertThat(captor.getValue().dca().rules().getFirst().conditions()).containsExactly(
                new DcaCondition(DcaIndicator.RSI, DcaOperator.LTE, null, new BigDecimal("35")),
                new DcaCondition(DcaIndicator.SMA, DcaOperator.LT, 200, null));
    }

    @Test
    void register_dca_with_fear_greed_threshold_over_100_is_400() throws Exception {
        mockMvc.perform(post("/api/accounts/{accountId}/trading-cycles", ACCOUNT_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(dcaBody("[{\"indicator\":\"FEAR_GREED\",\"operator\":\"LTE\",\"threshold\":101}]")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void register_dca_with_invalid_sma_period_is_400() throws Exception {
        mockMvc.perform(post("/api/accounts/{accountId}/trading-cycles", ACCOUNT_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(dcaBody("[{\"indicator\":\"SMA\",\"operator\":\"LT\",\"smaPeriod\":60}]")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void register_dca_with_null_condition_element_is_400() throws Exception {
        mockMvc.perform(post("/api/accounts/{accountId}/trading-cycles", ACCOUNT_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(dcaBody("[null]")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void register_dca_invalidDayOfWeek_returns400() throws Exception {
        mockMvc.perform(post("/api/accounts/{accountId}/trading-cycles", ACCOUNT_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(dcaBody("[]").replace("\"frequency\":\"MONTHLY\",\"dayOfWeek\":null",
                                "\"frequency\":\"WEEKLY\",\"dayOfWeek\":\"SATURDAY\"")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void reconfigureDca_returns_typed_conditions() throws Exception {
        DcaRule rule = new DcaRule(KEY, OrderDirection.BUY, DcaFrequency.MONTHLY, null, null, OrderType.MOC,
                new DcaSizing(DcaSizingType.AMOUNT, new BigDecimal("300"), null), DcaShortfallPolicy.REJECT, List.of(
                new DcaCondition(DcaIndicator.RSI, DcaOperator.LTE, null, new BigDecimal("35")),
                new DcaCondition(DcaIndicator.SMA, DcaOperator.LT, 200, null)));
        when(tradingCycle.getById(CYCLE_ID, USER_ID)).thenReturn(dcaDetail(rule));

        mockMvc.perform(put("/api/trading-cycles/{id}/dca-config", CYCLE_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(configBody("[]")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dca.rules[0].conditions[0].indicator").value("RSI"))
                .andExpect(jsonPath("$.dca.rules[0].conditions[0].threshold").value(35))
                .andExpect(jsonPath("$.dca.rules[0].conditions[1].smaPeriod").value(200));
    }

    @Test
    void reconfigureDca_returns200WithDcaBlock() throws Exception {
        when(tradingCycle.getById(CYCLE_ID, USER_ID)).thenReturn(dcaDetail());

        mockMvc.perform(put("/api/trading-cycles/{id}/dca-config", CYCLE_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(configBody("[]")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dca.rules[0].sizing.amount").value(300))
                .andExpect(jsonPath("$.dca.amount").doesNotExist());
        verify(dcaConfig).updateConfig(CYCLE_ID, USER_ID, DCA_CONFIG);
    }

    @Test
    void reconfigureDca_keepsRuleKey() throws Exception {
        when(tradingCycle.getById(CYCLE_ID, USER_ID)).thenReturn(dcaDetail());

        mockMvc.perform(put("/api/trading-cycles/{id}/dca-config", CYCLE_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(configBody("[]").replace("\"ruleKey\":null", "\"ruleKey\":\"" + KEY + "\"")))
                .andExpect(status().isOk());
        ArgumentCaptor<DcaStrategyConfig> captor = ArgumentCaptor.forClass(DcaStrategyConfig.class);
        verify(dcaConfig).updateConfig(eq(CYCLE_ID), eq(USER_ID), captor.capture());
        assertThat(captor.getValue().rules().getFirst().ruleKey()).isEqualTo(KEY);
    }

    @Test
    void reconfigureDca_unknownRuleKey_returns400() throws Exception {
        doThrow(new IllegalArgumentException("존재하지 않는 규칙입니다"))
                .when(dcaConfig).updateConfig(eq(CYCLE_ID), any(), any());

        mockMvc.perform(put("/api/trading-cycles/{id}/dca-config", CYCLE_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(configBody("[]").replace("\"ruleKey\":null", "\"ruleKey\":\"" + KEY + "\"")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("존재하지 않는 규칙입니다"));
    }

    @Test
    void lists_dca_executions() throws Exception {
        when(dcaExecutionQueryService.list(eq(CYCLE_ID), any(), eq(DcaExecutionFilter.NONE), eq(PageQuery.of(null, null)))).thenReturn(
                new CursorPage<>(List.of(new DcaExecutionRow(
                        DcaExecution.skipped(CYCLE_ID, KEY, com.kista.shared.kernel.OrderDirection.SELL, LocalDate.of(2026, 8, 31),
                                DcaSkipReason.CONDITION_NOT_MET, "RSI(14) 48.20 > 35", null),
                        LocalDate.of(2026, 8, 30), null)), "next-cursor", true));
        mockMvc.perform(get("/api/trading-cycles/{id}/dca-executions", CYCLE_ID).with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].status").value("SKIPPED"))
                .andExpect(jsonPath("$.items[0].ruleKey").value(KEY))
                .andExpect(jsonPath("$.items[0].direction").value("SELL"))
                .andExpect(jsonPath("$.items[0].skipReason").value("CONDITION_NOT_MET"))
                .andExpect(jsonPath("$.items[0].kstTradeDate").value("2026-08-31"))
                .andExpect(jsonPath("$.items[0].usSessionDate").value("2026-08-30"))
                .andExpect(jsonPath("$.items[0].order").value(org.hamcrest.Matchers.nullValue()))
                .andExpect(jsonPath("$.nextCursor").value("next-cursor"))
                .andExpect(jsonPath("$.hasMore").value(true))
                .andExpect(jsonPath("$.totalElements").doesNotExist());
    }

    @Test
    void lists_dca_executions_passes_filters_and_cursor() throws Exception {
        var expected = new DcaExecutionFilter(LocalDate.of(2026, 8, 1), LocalDate.of(2026, 8, 31), com.kista.shared.kernel.OrderDirection.SELL, KEY);
        when(dcaExecutionQueryService.list(eq(CYCLE_ID), any(), eq(expected), eq(PageQuery.of("abc", 25)))).thenReturn(new CursorPage<>(List.of(), null, false));
        mockMvc.perform(get("/api/trading-cycles/{id}/dca-executions", CYCLE_ID)
                        .param("from", "2026-08-01").param("to", "2026-08-31").param("direction", "SELL").param("ruleKey", KEY)
                        .param("cursor", "abc").param("size", "25")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasMore").value(false))
                .andExpect(jsonPath("$.nextCursor").doesNotExist());
    }

    @Test
    void lists_dca_executions_invalid_cursor_returns400() throws Exception {
        when(dcaExecutionQueryService.list(any(), any(), any(), any())).thenThrow(new IllegalArgumentException("커서가 올바르지 않습니다."));
        mockMvc.perform(get("/api/trading-cycles/{id}/dca-executions", CYCLE_ID).param("cursor", "bad").with(authentication(userToken(USER_ID))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void lists_dca_executions_notOwner_returns403() throws Exception {
        when(dcaExecutionQueryService.list(any(), any(), any(), any())).thenThrow(new SecurityException("소유권 불일치"));
        mockMvc.perform(get("/api/trading-cycles/{id}/dca-executions", CYCLE_ID).with(authentication(userToken(USER_ID))))
                .andExpect(status().isForbidden());
    }

    @Test
    void get_carriesAllowedAndBlockedActions() throws Exception {
        // 보유 수량 있는 운영 중 INFINITE — 보관·시드 수정은 HAS_HOLDINGS로 막히고 재개는 ALREADY_ACTIVE
        Strategy strategy = new Strategy(CYCLE_ID, ACCOUNT_ID, com.kista.shared.kernel.StrategyType.INFINITE,
                com.kista.tradingcore.trading.domain.model.StrategyStatus.ACTIVE, com.kista.shared.kernel.StrategyTicker.SOXL,
                com.kista.tradingcore.trading.domain.model.StrategyCycleSeedType.NONE);
        when(tradingCycle.getById(CYCLE_ID, USER_ID)).thenReturn(
                new StrategyDetail(strategy, new BigDecimal("1000"), LocalDate.of(2026, 1, 5), 20, false, 1.0, 3, null, null, true, new BigDecimal("500"), null));

        mockMvc.perform(get("/api/trading-cycles/{id}", CYCLE_ID).with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.allowedActions").value(org.hamcrest.Matchers.contains("PAUSE", "DELETE", "INJECT_CAPITAL", "WITHDRAW_CAPITAL")))
                .andExpect(jsonPath("$.blockedActions[0].action").value("RESUME"))
                .andExpect(jsonPath("$.blockedActions[0].reasonCode").value("ALREADY_ACTIVE"))
                .andExpect(jsonPath("$.blockedActions[1].action").value("ARCHIVE"))
                .andExpect(jsonPath("$.blockedActions[1].reasonCode").value("HAS_HOLDINGS"))
                .andExpect(jsonPath("$.blockedActions[2].action").value("EDIT_SEED"))
                .andExpect(jsonPath("$.blockedActions[2].reasonCode").value("HAS_HOLDINGS"))
                .andExpect(jsonPath("$.blockedActions.length()").value(3));
    }

    @Test
    void preview_carriesWarnings() throws Exception {
        // BUY 계획 + 원장 부족 → LEDGER_SHORTFALL 한 건
        var buy = com.kista.tradingcore.matching.domain.model.PlannedOrder.of(LocalDate.of(2026, 1, 5),
                com.kista.shared.kernel.StrategyTicker.SOXL, OrderType.LOC, OrderDirection.BUY, 1, new BigDecimal("100"));
        var preview = new com.kista.tradingcore.trading.domain.model.NextOrdersPreview(
                LocalDate.of(2026, 1, 5), null, List.of(buy), null, List.of(), BigDecimal.ZERO,
                new com.kista.tradingcore.trading.domain.model.LedgerCheckPreview(new BigDecimal("50"), new BigDecimal("100"), false, false),
                null, null, false);
        when(tradingExecution.preview(eq(CYCLE_ID), any())).thenReturn(preview);

        mockMvc.perform(get("/api/trading-cycles/{id}/preview", CYCLE_ID).with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.warnings.length()").value(1))
                .andExpect(jsonPath("$.warnings[0].code").value("LEDGER_SHORTFALL"))
                .andExpect(jsonPath("$.warnings[0].detail").value("전략 원장 예수금이 부족해 매수가 접수되지 않습니다(원장 $50.00 / 필요 $100.00)."));
    }

    // --- 검증 전용 엔드포인트 — 통과·거절 모두 200 + {fieldErrors, warnings, derived} ---

    @Test
    void validateRegistration_returns200_withFieldErrorsWarningsAndDerived() throws Exception {
        StrategyValidation result = new StrategyValidation(
                List.of(new StrategyValidation.FieldError("scheduledStartDate", "시작예정일은 오늘 이후여야 합니다.")),
                List.of(new StrategyValidation.Warning(StrategyValidation.Code.AVAILABLE_CASH_EXCEEDED, "경고 문장입니다.")),
                new StrategyValidation.Derived(StrategyTicker.SOXL, 20, null, null, null, null, null,
                        new BigDecimal("60"), new BigDecimal("2400"), null, new BigDecimal("1000")));
        when(tradingCycle.validateRegistration(eq(USER_ID), eq(ACCOUNT_ID), any())).thenReturn(result);

        mockMvc.perform(post("/api/accounts/{accountId}/trading-cycle-validations", ACCOUNT_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"type":"INFINITE","scheduledStartDate":"2000-01-01"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fieldErrors[0].field").value("scheduledStartDate"))
                .andExpect(jsonPath("$.fieldErrors[0].detail").value("시작예정일은 오늘 이후여야 합니다."))
                .andExpect(jsonPath("$.warnings[0].code").value("AVAILABLE_CASH_EXCEEDED"))
                .andExpect(jsonPath("$.derived.ticker").value("SOXL"))
                .andExpect(jsonPath("$.derived.minSeed").value(2400));

        verify(tradingCycle).validateRegistration(eq(USER_ID), eq(ACCOUNT_ID),
                argThat(cmd -> cmd.type() == StrategyType.INFINITE && LocalDate.of(2000, 1, 1).equals(cmd.scheduledStartDate())));
        verify(tradingCycle, never()).register(any(), any(), any());
    }

    @Test
    void validateUpdate_returns200_andPassesUpdateCommand() throws Exception {
        when(tradingCycle.validateUpdate(eq(CYCLE_ID), eq(USER_ID), any()))
                .thenReturn(new StrategyValidation(List.of(), List.of(), StrategyValidation.Derived.EMPTY));

        mockMvc.perform(post("/api/trading-cycles/{id}/update-validations", CYCLE_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"type":"INFINITE","initialDeposit":3000}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fieldErrors").isEmpty())
                .andExpect(jsonPath("$.warnings").isEmpty());

        verify(tradingCycle).validateUpdate(eq(CYCLE_ID), eq(USER_ID),
                argThat(cmd -> cmd.newSeed() != null && cmd.newSeed().compareTo(new BigDecimal("3000")) == 0));
        verify(tradingCycle, never()).update(any(), any(), any());
    }

    @Test
    void validateVrConfig_returns200_andDoesNotReconfigure() throws Exception {
        when(vrReconfigure.validate(eq(CYCLE_ID), eq(USER_ID), any()))
                .thenReturn(new StrategyValidation(List.of(new StrategyValidation.FieldError("gMax", "상한 오류입니다.")), List.of(),
                        StrategyValidation.Derived.EMPTY));

        mockMvc.perform(post("/api/trading-cycles/{id}/vr-config-validations", CYCLE_ID)
                        .with(csrf()).with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"gMax":5}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fieldErrors[0].field").value("gMax"));

        verify(vrReconfigure, never()).reconfigure(any(), any(), any());
    }

    @Test
    void history_range는_고정_Clock_기준_from과_to_null을_서비스로_넘긴다() throws Exception {
        when(tradingCycle.getByStrategy(any(), any(), any(), any(), any(PageQuery.class)))
                .thenReturn(new CursorPage<>(List.of(), null, false));
        mockMvc.perform(get("/api/trading-cycles/" + CYCLE_ID + "/history").param("range", "LAST_7_DAYS")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk());
        verify(tradingCycle).getByStrategy(eq(CYCLE_ID), any(), eq(DateRangePreset.LAST_7_DAYS.startDate(LocalDate.now(FixedClockTestConfig.FIXED))), isNull(), any(PageQuery.class));
    }

    @Test
    void history_range와_from을_함께_주면_400() throws Exception {
        mockMvc.perform(get("/api/trading-cycles/" + CYCLE_ID + "/history").param("range", "LAST_7_DAYS").param("from", "2026-01-01")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void history_from_to는_그대로_서비스로_넘긴다() throws Exception {
        when(tradingCycle.getByStrategy(any(), any(), any(), any(), any(PageQuery.class)))
                .thenReturn(new CursorPage<>(List.of(), null, false));
        mockMvc.perform(get("/api/trading-cycles/" + CYCLE_ID + "/history").param("from", "2026-01-01").param("to", "2026-01-31")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk());
        verify(tradingCycle).getByStrategy(eq(CYCLE_ID), any(), eq(LocalDate.of(2026, 1, 1)), eq(LocalDate.of(2026, 1, 31)), any(PageQuery.class));
    }

    @Test
    void orders_range는_고정_Clock_기준_from과_to_null을_서비스로_넘긴다() throws Exception {
        when(tradingCycle.getOrdersByStrategy(any(), any(), any(StrategyOrderFilter.class), any(PageQuery.class)))
                .thenReturn(new CursorPage<>(List.of(), null, false));
        mockMvc.perform(get("/api/trading-cycles/" + CYCLE_ID + "/orders").param("range", "LAST_7_DAYS")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk());
        ArgumentCaptor<StrategyOrderFilter> captor = ArgumentCaptor.forClass(StrategyOrderFilter.class);
        verify(tradingCycle).getOrdersByStrategy(eq(CYCLE_ID), any(), captor.capture(), any(PageQuery.class));
        assertThat(captor.getValue().from()).isEqualTo(DateRangePreset.LAST_7_DAYS.startDate(LocalDate.now(FixedClockTestConfig.FIXED)));
        assertThat(captor.getValue().to()).isNull();
    }

    @Test
    void orders_range와_from을_함께_주면_400() throws Exception {
        mockMvc.perform(get("/api/trading-cycles/" + CYCLE_ID + "/orders").param("range", "LAST_7_DAYS").param("from", "2026-01-01")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void orders_from_to는_그대로_서비스로_넘긴다() throws Exception {
        when(tradingCycle.getOrdersByStrategy(any(), any(), any(StrategyOrderFilter.class), any(PageQuery.class)))
                .thenReturn(new CursorPage<>(List.of(), null, false));
        mockMvc.perform(get("/api/trading-cycles/" + CYCLE_ID + "/orders").param("from", "2026-01-01").param("to", "2026-01-31")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk());
        ArgumentCaptor<StrategyOrderFilter> captor = ArgumentCaptor.forClass(StrategyOrderFilter.class);
        verify(tradingCycle).getOrdersByStrategy(eq(CYCLE_ID), any(), captor.capture(), any(PageQuery.class));
        assertThat(captor.getValue().from()).isEqualTo(LocalDate.of(2026, 1, 1));
        assertThat(captor.getValue().to()).isEqualTo(LocalDate.of(2026, 1, 31));
    }

    @Test
    void dcaExecutions_range는_고정_Clock_기준_from과_to_null을_서비스로_넘긴다() throws Exception {
        when(dcaExecutionQueryService.list(any(), any(), any(), any())).thenReturn(new CursorPage<>(List.of(), null, false));
        mockMvc.perform(get("/api/trading-cycles/" + CYCLE_ID + "/dca-executions").param("range", "LAST_7_DAYS")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk());
        ArgumentCaptor<DcaExecutionFilter> captor = ArgumentCaptor.forClass(DcaExecutionFilter.class);
        verify(dcaExecutionQueryService).list(eq(CYCLE_ID), any(), captor.capture(), any(PageQuery.class));
        assertThat(captor.getValue().from()).isEqualTo(DateRangePreset.LAST_7_DAYS.startDate(LocalDate.now(FixedClockTestConfig.FIXED)));
        assertThat(captor.getValue().to()).isNull();
    }

    @Test
    void dcaExecutions_range와_from을_함께_주면_400() throws Exception {
        mockMvc.perform(get("/api/trading-cycles/" + CYCLE_ID + "/dca-executions").param("range", "LAST_7_DAYS").param("from", "2026-01-01")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void dcaExecutions_from_to는_그대로_서비스로_넘긴다() throws Exception {
        when(dcaExecutionQueryService.list(any(), any(), any(), any())).thenReturn(new CursorPage<>(List.of(), null, false));
        mockMvc.perform(get("/api/trading-cycles/" + CYCLE_ID + "/dca-executions").param("from", "2026-01-01").param("to", "2026-01-31")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk());
        ArgumentCaptor<DcaExecutionFilter> captor = ArgumentCaptor.forClass(DcaExecutionFilter.class);
        verify(dcaExecutionQueryService).list(eq(CYCLE_ID), any(), captor.capture(), any(PageQuery.class));
        assertThat(captor.getValue().from()).isEqualTo(LocalDate.of(2026, 1, 1));
        assertThat(captor.getValue().to()).isEqualTo(LocalDate.of(2026, 1, 31));
    }
}
