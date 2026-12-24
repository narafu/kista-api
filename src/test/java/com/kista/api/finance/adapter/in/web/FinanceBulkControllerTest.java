package com.kista.api.finance.adapter.in.web;

import com.kista.api.finance.application.service.BulkFinanceRegisterService;
import com.kista.api.finance.domain.model.AssetClass;
import com.kista.api.finance.domain.model.BulkFinanceRegisterResult;
import com.kista.api.finance.domain.model.BulkRegisterPreview;
import com.kista.api.finance.domain.model.BulkRegisterPreview.GroupNode;
import com.kista.api.finance.domain.model.BulkRegisterPreview.Item;
import com.kista.api.finance.domain.model.BulkRegisterPreview.PathSegment;
import com.kista.api.finance.domain.model.Market;
import com.kista.api.ops.adapter.out.persistence.audit.AppErrorLogStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.YearMonth;
import java.util.List;
import java.util.UUID;

import static com.kista.shared.support.WebMvcTestSupport.userToken;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(FinanceBulkController.class)
@Execution(ExecutionMode.SAME_THREAD)
class FinanceBulkControllerTest {

    @Autowired MockMvc mockMvc;

    @MockitoBean AppErrorLogStore appErrorLogStore;
    @MockitoBean BulkFinanceRegisterService bulkFinanceRegisterService;

    private static final UUID USER_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Test
    void preview_returnsGroupTreeWithoutIncludedFlag() throws Exception {
        UUID catId = UUID.randomUUID();
        UUID itemId = UUID.randomUUID();
        UUID groupId = UUID.randomUUID();
        Item item = new Item(itemId, groupId, catId, "예금", List.of(new PathSegment(catId, "예금", 0)),
                null, 5_000_000L, AssetClass.CASH, Market.DOMESTIC, null, null, null, null, null);
        BulkRegisterPreview preview = new BulkRegisterPreview(
                List.of(new GroupNode(catId, "예금", 0, List.of(item), List.of())), List.of(), List.of(), List.of(), 2);
        when(bulkFinanceRegisterService.preview(USER_ID, YearMonth.of(2026, 7))).thenReturn(preview);

        mockMvc.perform(get("/api/finance/bulk-register/preview").param("sourceMonth", "2026-07")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.excludedTransactionCount").value(2))
                .andExpect(jsonPath("$.asset[0].name").value("예금"))
                .andExpect(jsonPath("$.asset[0].items[0].id").value(itemId.toString()))
                .andExpect(jsonPath("$.asset[0].items[0].groupId").value(groupId.toString())) // 개인/그룹 기록 구분
                .andExpect(jsonPath("$.asset[0].items[0].assetClass").value("CASH"))
                .andExpect(jsonPath("$.asset[0].items[0].market").value("DOMESTIC"))
                .andExpect(jsonPath("$.asset[0].items[0].memo").value(nullValue()))
                .andExpect(jsonPath("$.asset[0].items[0].included").doesNotExist())
                .andExpect(jsonPath("$.income").isEmpty());
    }

    @Test
    void register_returnsLegacyFailuresAndStructuredFailedItems() throws Exception {
        // failures(하위 호환 문구)와 failedItems(종류·0부터 순번·코드·문구)를 함께 내려준다
        when(bulkFinanceRegisterService.register(any(), anyBoolean(), any(), any())).thenReturn(new BulkFinanceRegisterResult(0, 1,
                List.of(new BulkFinanceRegisterResult.FailedItem(BulkFinanceRegisterResult.Kind.ASSET, 0,
                        BulkFinanceRegisterResult.FailureCode.MONTH_CLOSED, "기록 점검이 완료된 달(2026-08)입니다."))));

        mockMvc.perform(post("/api/finance/bulk-register")
                        .contentType(MediaType.APPLICATION_JSON).content("{}")
                        .with(csrf()).with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transactionSuccessCount").value(1))
                .andExpect(jsonPath("$.failures[0]").value("자산 1번째: 기록 점검이 완료된 달(2026-08)입니다."))
                .andExpect(jsonPath("$.failedItems[0].kind").value("ASSET"))
                .andExpect(jsonPath("$.failedItems[0].index").value(0))
                .andExpect(jsonPath("$.failedItems[0].code").value("MONTH_CLOSED"))
                .andExpect(jsonPath("$.failedItems[0].message").value("기록 점검이 완료된 달(2026-08)입니다."));
    }

    @Test
    void register_nullItemOrOverLimitAmount_returns400() throws Exception {
        // 항목은 단건 요청 검증을 그대로 받는다 — null 원소(예전 NPE 500)·금액 상한 초과는 400
        mockMvc.perform(post("/api/finance/bulk-register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"assets\":[null],\"transactions\":[{\"categoryId\":\"" + UUID.randomUUID()
                                + "\",\"transactionDate\":\"2026-08-01\",\"amount\":1000000000000}]}")
                        .with(csrf()).with(authentication(userToken(USER_ID))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors[?(@.field == 'transactions[0].amount')]").exists());

        verifyNoInteractions(bulkFinanceRegisterService);
    }

    @Test
    void preview_invalidSourceMonth_returns400() throws Exception {
        mockMvc.perform(get("/api/finance/bulk-register/preview").param("sourceMonth", "2026-13")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isBadRequest());
    }
}
