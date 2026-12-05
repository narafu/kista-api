package com.kista.tradingcore.stats.adapter.in.web;

import com.kista.shared.support.FixedClockTestConfig;
import com.kista.shared.platform.time.DateRangePreset;
import java.time.LocalDate;
import org.springframework.context.annotation.Import;
import com.kista.tradingcore.broker.domain.model.DailyTransaction;
import com.kista.tradingcore.broker.domain.model.DailyTransactionResult;
import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.OrderDirection;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.KeysetCursor;
import com.kista.shared.platform.page.PageQuery;
import org.mockito.ArgumentCaptor;
import com.kista.tradingcore.stats.application.service.AccountStatisticsService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

import static com.kista.shared.support.WebMvcTestSupport.*;
import static org.mockito.ArgumentMatchers.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@Import(FixedClockTestConfig.class)
@WebMvcTest(DashboardController.class)
@Execution(ExecutionMode.SAME_THREAD)
class DashboardControllerTest {

    @Autowired MockMvc mockMvc;

    @MockitoBean AccountStatisticsService accountStatistics;

    private static final UUID ACCOUNT_ID = UUID.fromString("00000000-0000-0000-0000-000000000099");

    @Test
    void cycleHistory_returns_page_with_date_params() throws Exception {
        when(accountStatistics.getByAccount(eq(ACCOUNT_ID), any(), any(), any(), any(PageQuery.class)))
                .thenReturn(new CursorPage<>(List.of(), null, false));

        mockMvc.perform(get("/api/accounts/" + ACCOUNT_ID + "/cycle-history")
                        .param("from", "2024-01-01").param("to", "2024-12-31")
                        .with(authentication(userToken(DEV_USER_UUID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray())
                .andExpect(jsonPath("$.hasMore").value(false));
    }

    @Test
    void cycleHistory_returns_page_without_date_params() throws Exception {
        // '전체' 선택 시 from/to 없어도 200 반환
        when(accountStatistics.getByAccount(eq(ACCOUNT_ID), any(), isNull(), isNull(), eq(PageQuery.of(null, null))))
                .thenReturn(new CursorPage<>(List.of(), null, false));

        mockMvc.perform(get("/api/accounts/" + ACCOUNT_ID + "/cycle-history")
                        .with(authentication(userToken(DEV_USER_UUID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray());
    }

    @Test
    void cycleHistory_returns_nextCursor_and_passes_cursor_to_service() throws Exception {
        String cursor = KeysetCursor.encode("2024-06-01T00:00:00Z", UUID.randomUUID().toString());
        when(accountStatistics.getByAccount(eq(ACCOUNT_ID), any(), any(), any(), any(PageQuery.class)))
                .thenReturn(new CursorPage<>(List.of(), cursor, true));

        mockMvc.perform(get("/api/accounts/" + ACCOUNT_ID + "/cycle-history")
                        .param("cursor", cursor).param("size", "10")
                        .with(authentication(userToken(DEV_USER_UUID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.hasMore").value(true))
                .andExpect(jsonPath("$.nextCursor").value(cursor));

        ArgumentCaptor<PageQuery> captor = ArgumentCaptor.forClass(PageQuery.class);
        verify(accountStatistics).getByAccount(eq(ACCOUNT_ID), any(), any(), any(), captor.capture());
        assertThat(captor.getValue()).isEqualTo(new PageQuery(cursor, 10));
    }

    @Test
    void cycleHistory_invalid_cursor_returns_400() throws Exception {
        when(accountStatistics.getByAccount(eq(ACCOUNT_ID), any(), any(), any(), any(PageQuery.class)))
                .thenThrow(new IllegalArgumentException("커서가 올바르지 않습니다."));

        mockMvc.perform(get("/api/accounts/" + ACCOUNT_ID + "/cycle-history")
                        .param("cursor", "!!!")
                        .with(authentication(userToken(DEV_USER_UUID))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void dailyTrades_returns_user_scoped_result_without_account_path() throws Exception {
        var result = new DailyTransactionResult(List.of(new DailyTransaction("2024-01-05", OrderDirection.BUY,
                StrategyTicker.BITO, "BITO", new BigDecimal("3"), new BigDecimal("30000"),
                new BigDecimal("90000"), Currency.KRW)));
        when(accountStatistics.getDailyTransactionsForUser(any(), any(), any())).thenReturn(result);

        mockMvc.perform(get("/api/daily-trades")
                        .param("from", "2024-01-01").param("to", "2024-01-31")
                        .with(authentication(userToken(DEV_USER_UUID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].quantity").value(3))
                .andExpect(jsonPath("$.items[0].tradeAmount").value(90000))
                .andExpect(jsonPath("$.items[0].currency").value("KRW"))
                .andExpect(jsonPath("$.items[0].tradeAmountUsd").doesNotExist())
                .andExpect(jsonPath("$.summary").doesNotExist())
                .andExpect(jsonPath("$.byDate[0].date").value("2024-01-05"))
                .andExpect(jsonPath("$.byDate[0].tradeCount").value(1))
                .andExpect(jsonPath("$.byDate[0].byCurrency[0].currency").value("KRW"))
                .andExpect(jsonPath("$.byDate[0].byCurrency[0].buyAmount").value(90000))
                .andExpect(jsonPath("$.byDate[0].byCurrency[0].buyCount").value(1))
                .andExpect(jsonPath("$.byDate[0].byCurrency[0].sellCount").value(0));
    }

    @Test
    void dailyTrades_invalid_range_returns400() throws Exception {
        when(accountStatistics.getDailyTransactionsForUser(any(), any(), any()))
                .thenThrow(new IllegalArgumentException("조회 기간은 최대 92일입니다."));

        mockMvc.perform(get("/api/daily-trades")
                        .param("from", "2024-01-01").param("to", "2024-12-31")
                        .with(authentication(userToken(DEV_USER_UUID))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void cycleHistory_range는_고정_Clock_기준_from과_to_null을_서비스로_넘긴다() throws Exception {
        when(accountStatistics.getByAccount(any(), any(), any(), any(), any(PageQuery.class)))
                .thenReturn(new CursorPage<>(List.of(), null, false));
        mockMvc.perform(get("/api/accounts/" + ACCOUNT_ID + "/cycle-history").param("range", "LAST_7_DAYS")
                        .with(authentication(userToken(DEV_USER_UUID))))
                .andExpect(status().isOk());
        verify(accountStatistics).getByAccount(eq(ACCOUNT_ID), any(), eq(DateRangePreset.LAST_7_DAYS.startDate(LocalDate.now(FixedClockTestConfig.FIXED))), isNull(), any(PageQuery.class));
    }

    @Test
    void cycleHistory_range와_from을_함께_주면_400() throws Exception {
        mockMvc.perform(get("/api/accounts/" + ACCOUNT_ID + "/cycle-history").param("range", "LAST_7_DAYS").param("from", "2026-01-01")
                        .with(authentication(userToken(DEV_USER_UUID))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void cycleHistory_from_to는_그대로_서비스로_넘긴다() throws Exception {
        when(accountStatistics.getByAccount(any(), any(), any(), any(), any(PageQuery.class)))
                .thenReturn(new CursorPage<>(List.of(), null, false));
        mockMvc.perform(get("/api/accounts/" + ACCOUNT_ID + "/cycle-history").param("from", "2026-01-01").param("to", "2026-01-31")
                        .with(authentication(userToken(DEV_USER_UUID))))
                .andExpect(status().isOk());
        verify(accountStatistics).getByAccount(eq(ACCOUNT_ID), any(), eq(LocalDate.of(2026, 1, 1)), eq(LocalDate.of(2026, 1, 31)), any(PageQuery.class));
    }
}
