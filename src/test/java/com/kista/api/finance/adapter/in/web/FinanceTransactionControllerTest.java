package com.kista.api.finance.adapter.in.web;

import com.kista.api.finance.domain.model.BudgetProgress;
import com.kista.api.finance.domain.model.FinanceCategory;
import com.kista.api.finance.domain.model.FinanceTransaction;
import com.kista.api.finance.domain.model.FinanceTransactionSort;
import com.kista.api.finance.domain.model.FlowPeriod;
import com.kista.shared.platform.page.CursorPage;
import com.kista.shared.platform.page.PageQuery;
import com.kista.api.finance.domain.model.FlowSummary;
import com.kista.api.finance.domain.model.FlowTrendPoint;
import com.kista.api.finance.domain.model.FinanceTransactionCommand;
import com.kista.api.finance.domain.model.FinanceTransactionPageRow;
import com.kista.shared.support.FixedClockTestConfig;
import com.kista.api.finance.application.service.FinanceTransactionService;
import com.kista.api.admin.application.port.output.AppErrorLogPort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

import static com.kista.shared.support.WebMvcTestSupport.*;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(FinanceTransactionController.class)
@Import(FixedClockTestConfig.class)
@Execution(ExecutionMode.SAME_THREAD)
class FinanceTransactionControllerTest {

    @Autowired MockMvc mockMvc;

    @MockitoBean AppErrorLogPort appErrorLogPort;
    @MockitoBean FinanceTransactionService financeTransactionService;

    private static final UUID USER_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    private FinanceTransaction sample() {
        return new FinanceTransaction(UUID.randomUUID(), null, UUID.randomUUID(), USER_ID,
                LocalDate.of(2026, 8, 1), 1000L, "메모", Instant.now());
    }

    @Test
    void list_withNoQueryParams_returnsEnvelopeWithoutNextCursorKey() throws Exception {
        when(financeTransactionService.list(any(), any(), any(), any()))
                .thenReturn(new CursorPage<>(List.of(sample()), null, false));

        mockMvc.perform(get("/api/finance/transactions")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray())
                .andExpect(jsonPath("$.hasMore").value(false))
                .andExpect(jsonPath("$.nextCursor").doesNotExist());
        verify(financeTransactionService).list(eq(USER_ID), any(), eq(FinanceTransactionSort.DEFAULT), eq(new PageQuery(null, 50)));
    }

    @Test
    void list_cursorRoundTrip_passesCursorAndNormalizedSize() throws Exception {
        when(financeTransactionService.list(any(), any(), any(), any()))
                .thenReturn(new CursorPage<>(List.of(sample()), "next-token", true));

        mockMvc.perform(get("/api/finance/transactions")
                        .param("sort", "amount,desc")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(jsonPath("$.nextCursor").value("next-token"))
                .andExpect(jsonPath("$.hasMore").value(true));

        mockMvc.perform(get("/api/finance/transactions")
                        .param("sort", "amount,desc").param("cursor", "next-token").param("size", "500")
                        .param("from", "2026-08-01").param("type", "EXPENSE").param("memo", "점심")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk());
        verify(financeTransactionService).list(eq(USER_ID), any(),
                eq(new FinanceTransactionSort(FinanceTransactionSort.Key.AMOUNT, false)), eq(new PageQuery("next-token", 200)));
    }

    @Test
    void list_invalidSort_returns400() throws Exception {
        mockMvc.perform(get("/api/finance/transactions")
                        .param("sort", "price,asc")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void create_returns201WithLocationHeader() throws Exception {
        UUID savedId = UUID.randomUUID();
        FinanceTransaction saved = new FinanceTransaction(savedId, null, UUID.randomUUID(), USER_ID,
                LocalDate.of(2026, 8, 1), 344000L, null, Instant.now());
        when(financeTransactionService.create(any(), anyBoolean(), any(FinanceTransactionCommand.class))).thenReturn(saved);

        mockMvc.perform(post("/api/finance/transactions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"categoryId\":\"" + saved.categoryId() + "\",\"transactionDate\":\"2026-08-01\",\"amount\":344000}")
                        .with(csrf()).with(authentication(userToken(USER_ID))))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/finance/transactions/" + savedId));

        // shareToGroup 미지정 시 기본 false로 서비스 호출
        verify(financeTransactionService).create(eq(USER_ID), eq(false), any(FinanceTransactionCommand.class));
    }

    @Test
    void create_withShareToGroupParam_passesTrueToUsecase() throws Exception {
        UUID savedId = UUID.randomUUID();
        UUID groupId = UUID.randomUUID();
        FinanceTransaction saved = new FinanceTransaction(savedId, groupId, UUID.randomUUID(), USER_ID,
                LocalDate.of(2026, 8, 1), 344000L, null, Instant.now());
        when(financeTransactionService.create(any(), anyBoolean(), any(FinanceTransactionCommand.class))).thenReturn(saved);

        mockMvc.perform(post("/api/finance/transactions")
                        .param("shareToGroup", "true")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"categoryId\":\"" + saved.categoryId() + "\",\"transactionDate\":\"2026-08-01\",\"amount\":344000}")
                        .with(csrf()).with(authentication(userToken(USER_ID))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.groupId").value(groupId.toString()));

        verify(financeTransactionService).create(eq(USER_ID), eq(true), any(FinanceTransactionCommand.class));
    }

    @Test
    void create_withoutCsrf_returns403() throws Exception {
        mockMvc.perform(post("/api/finance/transactions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"categoryId\":\"" + UUID.randomUUID() + "\",\"transactionDate\":\"2026-08-01\",\"amount\":344000}")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isForbidden());
    }

    @Test
    void update_returns200() throws Exception {
        UUID id = UUID.randomUUID();
        UUID categoryId = UUID.randomUUID();
        FinanceTransaction updated = new FinanceTransaction(id, null, categoryId, USER_ID,
                LocalDate.of(2026, 8, 2), 500000L, "메모", Instant.now());
        when(financeTransactionService.update(any(), any(), any(FinanceTransactionCommand.class))).thenReturn(updated);

        mockMvc.perform(put("/api/finance/transactions/{id}", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"categoryId\":\"" + categoryId + "\",\"transactionDate\":\"2026-08-02\",\"amount\":500000,\"memo\":\"메모\"}")
                        .with(csrf()).with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.amount").value(500000));
    }

    @Test
    void delete_returns204() throws Exception {
        UUID id = UUID.randomUUID();

        mockMvc.perform(delete("/api/finance/transactions/{id}", id)
                        .with(csrf()).with(authentication(userToken(USER_ID))))
                .andExpect(status().isNoContent());

        verify(financeTransactionService).delete(id, USER_ID);
    }

    @Test
    void share_returns200WithGroupId() throws Exception {
        UUID id = UUID.randomUUID();
        UUID groupId = UUID.randomUUID();
        FinanceTransaction shared = new FinanceTransaction(id, groupId, UUID.randomUUID(), USER_ID,
                LocalDate.of(2026, 8, 1), 344000L, null, Instant.now());
        when(financeTransactionService.shareToGroup(id, USER_ID)).thenReturn(shared);

        mockMvc.perform(patch("/api/finance/transactions/{id}/share", id)
                        .with(csrf()).with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.groupId").value(groupId.toString()));
    }

    @Test
    void unshare_returns200WithNullGroupId() throws Exception {
        UUID id = UUID.randomUUID();
        FinanceTransaction personal = new FinanceTransaction(id, null, UUID.randomUUID(), USER_ID,
                LocalDate.of(2026, 8, 1), 344000L, null, Instant.now());
        when(financeTransactionService.unshare(id, USER_ID)).thenReturn(personal);

        mockMvc.perform(patch("/api/finance/transactions/{id}/unshare", id)
                        .with(csrf()).with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.groupId").value(nullValue()));
    }

    @Test
    void summary_returns200WithShape() throws Exception {
        when(financeTransactionService.summary(eq(USER_ID), eq(FinanceCategory.Type.EXPENSE),
                eq(new FlowPeriod(YearMonth.of(2026, 8), FlowPeriod.Mode.MONTHLY))))
                .thenReturn(new FlowSummary(3_500_000L, 12, 3_000_000L, null, 3_200_000L, null, new BigDecimal("0.4521")));

        mockMvc.perform(get("/api/finance/transactions/summary")
                        .param("type", "EXPENSE").param("mode", "MONTHLY").param("month", "2026-08")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(3_500_000))
                .andExpect(jsonPath("$.count").value(12))
                .andExpect(jsonPath("$.previousTotal").value(3_000_000))
                .andExpect(jsonPath("$.previousYearTotal").value(nullValue()))
                .andExpect(jsonPath("$.yearlyAverage").value(3_200_000))
                .andExpect(jsonPath("$.remaining").value(nullValue()))
                .andExpect(jsonPath("$.incomeRatio").value(0.4521));
    }

    @Test
    void summary_withAssetType_returns400() throws Exception {
        when(financeTransactionService.summary(any(), eq(FinanceCategory.Type.ASSET), any()))
                .thenThrow(new IllegalArgumentException("자산 유형은 거래 집계에 사용할 수 없습니다."));

        mockMvc.perform(get("/api/finance/transactions/summary")
                        .param("type", "ASSET").param("mode", "MONTHLY").param("month", "2026-08")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void trend_returns200WithMonthLabel() throws Exception {
        UUID rootId = UUID.randomUUID();
        when(financeTransactionService.trend(eq(USER_ID), eq(FinanceCategory.Type.EXPENSE),
                eq(new FlowPeriod(YearMonth.of(2026, 8), FlowPeriod.Mode.MONTHLY)), eq(2)))
                .thenReturn(List.of(new FlowTrendPoint("2026-08", 2000L, List.of(new FlowTrendPoint.RootAmount(rootId, 2000L)))));

        mockMvc.perform(get("/api/finance/transactions/trend")
                        .param("type", "EXPENSE").param("mode", "MONTHLY").param("month", "2026-08").param("range", "2")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.points[0].period").value("2026-08"))
                .andExpect(jsonPath("$.points[0].amount").value(2000))
                .andExpect(jsonPath("$.points[0].byCategory[0].categoryId").value(rootId.toString()))
                .andExpect(jsonPath("$.points[0].byCategory[0].amount").value(2000));
    }

    @Test
    void trend_withRangeOver120_returns400() throws Exception {
        when(financeTransactionService.trend(eq(USER_ID), eq(FinanceCategory.Type.EXPENSE), any(), eq(121)))
                .thenThrow(new IllegalArgumentException("조회 기간은 1 이상 120 이하여야 합니다."));

        mockMvc.perform(get("/api/finance/transactions/trend")
                        .param("type", "EXPENSE").param("mode", "MONTHLY").param("month", "2026-08").param("range", "121")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void trend_withInvalidMonth_returns400() throws Exception {
        mockMvc.perform(get("/api/finance/transactions/trend")
                        .param("type", "EXPENSE").param("mode", "MONTHLY").param("month", "2026-13")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(financeTransactionService);
    }

    @Test
    void budgetProgress_returns200WithTree() throws Exception {
        UUID categoryId = UUID.randomUUID();
        UUID budgetId = UUID.randomUUID();
        var node = new BudgetProgress.Node(categoryId, "식비", 0, false, budgetId, 1200L, 100L, 1100L,
                new BigDecimal("0.0833"), List.of());
        when(financeTransactionService.budgetProgress(eq(USER_ID), eq(FinanceCategory.Type.EXPENSE),
                eq(new FlowPeriod(YearMonth.of(2025, 3), FlowPeriod.Mode.YEARLY))))
                .thenReturn(new BudgetProgress(List.of(node), List.of(new BudgetProgress.Unbudgeted(UUID.randomUUID(), "교통", 35L))));

        mockMvc.perform(get("/api/finance/transactions/budget-progress")
                        .param("type", "EXPENSE").param("mode", "YEARLY").param("month", "2025-03")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nodes[0].categoryId").value(categoryId.toString()))
                .andExpect(jsonPath("$.nodes[0].isGroup").value(false))
                .andExpect(jsonPath("$.nodes[0].budgetId").value(budgetId.toString()))
                .andExpect(jsonPath("$.nodes[0].usageRatio").value(0.0833))
                .andExpect(jsonPath("$.nodes[0].children").isArray())
                .andExpect(jsonPath("$.unbudgeted[0].categoryName").value("교통"));
    }

    @Test
    void budgetProgress_withUnknownMode_returns400() throws Exception {
        mockMvc.perform(get("/api/finance/transactions/budget-progress")
                        .param("type", "EXPENSE").param("mode", "WEEKLY").param("month", "2026-08")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(financeTransactionService);
    }

    @Test
    void restore_returns204AndCallsService() throws Exception {
        UUID id = UUID.randomUUID();

        mockMvc.perform(post("/api/finance/transactions/{id}/restore", id)
                        .with(csrf()).with(authentication(userToken(USER_ID))))
                .andExpect(status().isNoContent());

        verify(financeTransactionService).restore(id, USER_ID);
    }

    @Test
    void restore_closedMonth_returns409WithCode() throws Exception {
        UUID id = UUID.randomUUID();
        doThrow(new com.kista.api.finance.domain.model.MonthlyClosing.MonthClosedException("2026-01"))
                .when(financeTransactionService).restore(id, USER_ID);

        mockMvc.perform(post("/api/finance/transactions/{id}/restore", id)
                        .with(csrf()).with(authentication(userToken(USER_ID))))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("MONTH_CLOSED"));
    }

    // ----- export (CSV) -----

    private static FinanceTransactionPageRow csvRow(String memo, long amount, FinanceCategory.Type type, UUID groupId) {
        FinanceTransaction t = new FinanceTransaction(UUID.randomUUID(), groupId, UUID.randomUUID(), USER_ID,
                LocalDate.of(2026, 8, 1), amount, memo, Instant.now());
        return new FinanceTransactionPageRow(t, "식비", type);
    }

    private String exportCsv(FinanceTransactionPageRow... rows) throws Exception {
        when(financeTransactionService.export(any(), any(), any())).thenReturn(List.of(rows));
        byte[] body = mockMvc.perform(get("/api/finance/transactions/export")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "text/csv;charset=UTF-8"))
                .andExpect(header().string("Content-Disposition", org.hamcrest.Matchers.containsString("attachment")))
                .andReturn().getResponse().getContentAsByteArray();
        // BOM(EF BB BF)으로 시작
        org.assertj.core.api.Assertions.assertThat(body).startsWith((byte) 0xEF, (byte) 0xBB, (byte) 0xBF);
        return new String(body, java.nio.charset.StandardCharsets.UTF_8);
    }

    @Test
    void export_writesHeaderRawAmountAndLabels() throws Exception {
        String csv = exportCsv(csvRow("점심", 1234567L, FinanceCategory.Type.EXPENSE, null),
                csvRow("회식", 5000L, FinanceCategory.Type.EXPENSE, UUID.randomUUID()));

        String[] lines = csv.split("\r\n");
        org.assertj.core.api.Assertions.assertThat(lines[0]).isEqualTo("\uFEFF거래일,유형,카테고리,금액,메모,공유");
        org.assertj.core.api.Assertions.assertThat(lines[1]).isEqualTo("2026-08-01,소비,식비,1234567,점심,개인");
        org.assertj.core.api.Assertions.assertThat(lines[2]).isEqualTo("2026-08-01,소비,식비,5000,회식,그룹");
    }

    @Test
    void export_neutralizesFormulaAndEscapesCommaQuote() throws Exception {
        String csv = exportCsv(csvRow("=SUM(A1)", 1L, FinanceCategory.Type.EXPENSE, null),
                csvRow("a,\"b\"", 2L, FinanceCategory.Type.EXPENSE, null));

        String[] lines = csv.split("\r\n");
        org.assertj.core.api.Assertions.assertThat(lines[1]).isEqualTo("2026-08-01,소비,식비,1,'=SUM(A1),개인");
        org.assertj.core.api.Assertions.assertThat(lines[2]).isEqualTo("2026-08-01,소비,식비,2,\"a,\"\"b\"\"\",개인");
    }

    @Test
    void export_nullCategoryTypeAndMemo_emptyCells() throws Exception {
        String csv = exportCsv(csvRow(null, 7L, null, null));

        org.assertj.core.api.Assertions.assertThat(csv.split("\r\n")[1]).isEqualTo("2026-08-01,,식비,7,,개인");
    }

    @Test
    void listAndExport_sameQuery_passSameFilterToService() throws Exception {
        UUID categoryId = UUID.randomUUID();
        UUID filterUser = UUID.randomUUID();
        when(financeTransactionService.list(any(), any(), any(), any())).thenReturn(new CursorPage<>(List.of(), null, false));
        when(financeTransactionService.export(any(), any(), any())).thenReturn(List.of());
        var query = new org.springframework.util.LinkedMultiValueMap<String, String>();
        query.add("range", "LAST_3_MONTHS");
        query.add("type", "EXPENSE");
        query.add("categoryId", categoryId.toString());
        query.add("memo", "점심");
        query.add("userId", filterUser.toString());

        mockMvc.perform(get("/api/finance/transactions").queryParams(query).with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/finance/transactions/export").queryParams(query).with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk());

        var listFilter = org.mockito.ArgumentCaptor.forClass(com.kista.api.finance.domain.model.FinanceTransactionListFilter.class);
        var exportFilter = org.mockito.ArgumentCaptor.forClass(com.kista.api.finance.domain.model.FinanceTransactionListFilter.class);
        verify(financeTransactionService).list(eq(USER_ID), listFilter.capture(), any(), any());
        verify(financeTransactionService).export(eq(USER_ID), exportFilter.capture(), eq(FinanceTransactionSort.DEFAULT));
        // range=LAST_3_MONTHS는 고정 Clock(KST 2026-01-06)의 오늘 기준 시작일로 해석된다
        LocalDate expectedFrom = LocalDate.now(com.kista.shared.support.FixedClockTestConfig.FIXED).minusMonths(3).plusDays(1);
        org.assertj.core.api.Assertions.assertThat(exportFilter.getValue()).isEqualTo(listFilter.getValue());
        org.assertj.core.api.Assertions.assertThat(exportFilter.getValue()).isEqualTo(
                new com.kista.api.finance.domain.model.FinanceTransactionListFilter(expectedFrom, null,
                        FinanceCategory.Type.EXPENSE, categoryId, "점심", filterUser));
    }

    @Test
    void export_rangeWithFrom_returns400() throws Exception {
        mockMvc.perform(get("/api/finance/transactions/export").param("range", "LAST_3_MONTHS").param("from", "2026-01-01")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void list_rangeWithFrom_returns400() throws Exception {
        mockMvc.perform(get("/api/finance/transactions").param("range", "LAST_3_MONTHS").param("from", "2026-01-01")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void restore_illegalState_returns400() throws Exception {
        UUID id = UUID.randomUUID();
        doThrow(new IllegalStateException("탈퇴한 사용자의 기록은 복구할 수 없습니다."))
                .when(financeTransactionService).restore(id, USER_ID);

        mockMvc.perform(post("/api/finance/transactions/{id}/restore", id)
                        .with(csrf()).with(authentication(userToken(USER_ID))))
                .andExpect(status().isBadRequest());
    }
}
