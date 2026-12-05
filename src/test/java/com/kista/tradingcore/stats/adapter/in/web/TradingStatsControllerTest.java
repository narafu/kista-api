package com.kista.tradingcore.stats.adapter.in.web;

import com.kista.shared.support.FixedClockTestConfig;
import com.kista.shared.platform.time.DateRangePreset;
import org.springframework.context.annotation.Import;
import com.kista.tradingcore.stats.domain.model.*;
import com.kista.tradingcore.stats.application.service.TradingStatsService;
import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.PageQuery;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static com.kista.shared.support.WebMvcTestSupport.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.kernel.StrategyTicker;

@Import(FixedClockTestConfig.class)
@WebMvcTest(TradingStatsController.class)
@Execution(ExecutionMode.SAME_THREAD)
class TradingStatsControllerTest {

    @Autowired MockMvc mockMvc;
    @MockitoBean TradingStatsService tradingStats;

    private static final UUID USER_ID = UUID.randomUUID();

    @Test
    void summary를_반환한다() throws Exception {
        when(tradingStats.getSummary(USER_ID, Currency.USD)).thenReturn(new StatsSummary(
                new BigDecimal("50.00"), new BigDecimal("10.00"), new BigDecimal("1000.00"),
                List.of(new StrategyTypeStats(StrategyType.INFINITE, 2, 1,
                        new BigDecimal("0.5000"), new BigDecimal("0.0250"), new BigDecimal("20.0"),
                        new BigDecimal("50.00"), new BigDecimal("10.00"))), List.of(Currency.USD)));

        mockMvc.perform(get("/api/stats/summary").with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalRealizedPnl").value(50.00))
                .andExpect(jsonPath("$.byType[0].type").value("INFINITE"))
                .andExpect(jsonPath("$.byType[0].winRate").value(0.5))
                .andExpect(jsonPath("$.totalActiveCycleCount").value(1));
    }

    @Test
    void summary는_currency_생략시_USD로_조회한다() throws Exception {
        when(tradingStats.getSummary(USER_ID, Currency.USD)).thenReturn(
                new StatsSummary(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, List.of(), List.of()));

        mockMvc.perform(get("/api/stats/summary").with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk());

        verify(tradingStats).getSummary(USER_ID, Currency.USD);
    }

    @Test
    void summary는_currency를_전달하고_availableCurrencies를_싣는다() throws Exception {
        when(tradingStats.getSummary(USER_ID, Currency.KRW)).thenReturn(
                new StatsSummary(BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, List.of(),
                        List.of(Currency.KRW)));

        mockMvc.perform(get("/api/stats/summary").param("currency", "KRW")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.availableCurrencies[0]").value("KRW"));
    }

    @Test
    void equity_curve를_반환한다() throws Exception {
        when(tradingStats.getEquityCurve(eq(USER_ID), eq(Currency.USD), isNull(), any(), any()))
                .thenReturn(new EquityCurve(
                        List.of(new EquityPoint(LocalDate.parse("2026-06-02"),
                                new BigDecimal("1000.00"), new BigDecimal("900.00")))));

        mockMvc.perform(get("/api/stats/equity-curve")
                        .param("from", "2026-06-01").param("to", "2026-06-30")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.points[0].date").value("2026-06-02"))
                .andExpect(jsonPath("$.points[0].totalAsset").value(1000.00))
                .andExpect(jsonPath("$.benchmark").doesNotExist());
    }

    @Test
    void equity_curve는_type_필터를_전달한다() throws Exception {
        when(tradingStats.getEquityCurve(eq(USER_ID), eq(Currency.USD), eq(StrategyType.VR), any(), any()))
                .thenReturn(new EquityCurve(List.of()));

        mockMvc.perform(get("/api/stats/equity-curve")
                        .param("type", "VR")
                        .param("from", "2026-06-01")
                        .param("to", "2026-06-30")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk());

        verify(tradingStats).getEquityCurve(
                USER_ID, Currency.USD, StrategyType.VR,
                LocalDate.parse("2026-06-01"), LocalDate.parse("2026-06-30"));
    }

    @Test
    void cycles는_계좌와_티커_필터와_커서를_전달한다() throws Exception {
        var accountId = UUID.randomUUID();
        when(tradingStats.getCyclePerformances(any(), any(), any(), any(), any(), any()))
                .thenReturn(new CursorPage<>(List.of(), null, false));

        mockMvc.perform(get("/api/stats/cycles")
                        .param("type", "INFINITE").param("accountId", accountId.toString()).param("ticker", "SOXL")
                        .param("status", "ACTIVE").param("cursor", "abc").param("size", "25")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk());

        verify(tradingStats).getCyclePerformances(
                USER_ID, StrategyType.INFINITE, accountId, StrategyTicker.SOXL, CycleStatusFilter.ACTIVE, PageQuery.of("abc", 25));
    }

    @Test
    void cycles를_커서_봉투로_반환한다() throws Exception {
        when(tradingStats.getCyclePerformances(eq(USER_ID), isNull(), isNull(), isNull(), isNull(), eq(PageQuery.of(null, null))))
                .thenReturn(new CursorPage<>(
                        List.of(new CyclePerformance(UUID.randomUUID(), UUID.randomUUID(), StrategyType.INFINITE,
                                StrategyTicker.SOXL, LocalDate.parse("2026-01-01"),
                                LocalDate.parse("2026-01-31"), new BigDecimal("1000.00"),
                                new BigDecimal("1100.00"), new BigDecimal("100.00"),
                                new BigDecimal("0.1000"), 30, true)),
                        "next-cursor", true));

        mockMvc.perform(get("/api/stats/cycles").with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].closed").value(true))
                .andExpect(jsonPath("$.nextCursor").value("next-cursor"))
                .andExpect(jsonPath("$.hasMore").value(true))
                .andExpect(jsonPath("$.totalElements").doesNotExist());
    }

    @Test
    void cycles_잘못된_커서는_400() throws Exception {
        when(tradingStats.getCyclePerformances(any(), any(), any(), any(), any(), any()))
                .thenThrow(new IllegalArgumentException("커서가 올바르지 않습니다."));

        mockMvc.perform(get("/api/stats/cycles").param("cursor", "bad").with(authentication(userToken(USER_ID))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void equityCurve_range는_고정_Clock_기준_from과_to_null을_서비스로_넘긴다() throws Exception {
        when(tradingStats.getEquityCurve(any(), any(), any(), any(), any())).thenReturn(new EquityCurve(List.of()));
        mockMvc.perform(get("/api/stats/equity-curve").param("range", "LAST_7_DAYS")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk());
        verify(tradingStats).getEquityCurve(eq(USER_ID), eq(Currency.USD), isNull(), eq(DateRangePreset.LAST_7_DAYS.startDate(LocalDate.now(FixedClockTestConfig.FIXED))), isNull());
    }

    @Test
    void equityCurve_range와_from을_함께_주면_400() throws Exception {
        mockMvc.perform(get("/api/stats/equity-curve").param("range", "LAST_7_DAYS").param("from", "2026-01-01")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void equityCurve_from_to는_그대로_서비스로_넘긴다() throws Exception {
        when(tradingStats.getEquityCurve(any(), any(), any(), any(), any())).thenReturn(new EquityCurve(List.of()));
        mockMvc.perform(get("/api/stats/equity-curve").param("from", "2026-01-01").param("to", "2026-01-31")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk());
        verify(tradingStats).getEquityCurve(eq(USER_ID), eq(Currency.USD), isNull(), eq(LocalDate.of(2026, 1, 1)), eq(LocalDate.of(2026, 1, 31)));
    }
}
