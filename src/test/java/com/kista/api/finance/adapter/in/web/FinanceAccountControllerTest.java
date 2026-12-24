package com.kista.api.finance.adapter.in.web;

import com.kista.api.finance.domain.model.FinanceAccount;
import com.kista.api.finance.domain.model.FinanceAccountCommand;
import com.kista.api.finance.application.service.FinanceAccountService;
import com.kista.api.ops.adapter.out.persistence.audit.AppErrorLogStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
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

@WebMvcTest(FinanceAccountController.class)
@Execution(ExecutionMode.SAME_THREAD)
class FinanceAccountControllerTest {

    @Autowired MockMvc mockMvc;

    @MockitoBean AppErrorLogStore appErrorLogStore;
    @MockitoBean FinanceAccountService financeAccountService;

    private static final UUID USER_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Test
    void list_returns200() throws Exception {
        when(financeAccountService.list(any())).thenReturn(List.of());

        mockMvc.perform(get("/api/finance/accounts")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items").isArray());
    }

    // 목록의 accountNo 평문은 kista-ui가 단건 조회로 옮길 때까지 함께 내린다
    @Test
    void list_carriesMaskedAccountNo() throws Exception {
        FinanceAccount withNo = new FinanceAccount(UUID.randomUUID(), null, USER_ID,
                FinanceAccount.Type.BANK, "월급통장", "12345678", null, null, null, Instant.now());
        FinanceAccount withoutNo = new FinanceAccount(UUID.randomUUID(), null, USER_ID,
                FinanceAccount.Type.BANK, "현금", null, null, null, null, Instant.now());
        when(financeAccountService.list(USER_ID)).thenReturn(List.of(withNo, withoutNo));

        mockMvc.perform(get("/api/finance/accounts")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].accountNoMasked").value("****5678"))
                .andExpect(jsonPath("$.items[0].accountNo").value("12345678"))
                .andExpect(jsonPath("$.items[1].accountNoMasked").value(nullValue()));
    }

    @Test
    void get_returnsFullAccountNo() throws Exception {
        UUID id = UUID.randomUUID();
        when(financeAccountService.get(id, USER_ID)).thenReturn(new FinanceAccount(id, null, USER_ID,
                FinanceAccount.Type.BANK, "월급통장", "12345678", null, null, null, Instant.now()));

        mockMvc.perform(get("/api/finance/accounts/{id}", id)
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.accountNo").value("12345678"))
                .andExpect(jsonPath("$.accountNoMasked").value("****5678"));
    }

    @Test
    void get_outsideLedger_returns403() throws Exception {
        UUID id = UUID.randomUUID();
        when(financeAccountService.get(id, USER_ID)).thenThrow(new SecurityException("계좌에 대한 접근 권한이 없습니다"));

        mockMvc.perform(get("/api/finance/accounts/{id}", id)
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isForbidden());
    }

    @Test
    void create_returns201WithLocationHeader() throws Exception {
        UUID savedId = UUID.randomUUID();
        FinanceAccount saved = new FinanceAccount(savedId, null, USER_ID,
                FinanceAccount.Type.SECURITIES, "토스증권 일반계좌", null, null, null, null, Instant.now());
        when(financeAccountService.create(any(), anyBoolean(), any(FinanceAccountCommand.class))).thenReturn(saved);

        mockMvc.perform(post("/api/finance/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"accountType\":\"SECURITIES\",\"name\":\"토스증권 일반계좌\"}")
                        .with(csrf()).with(authentication(userToken(USER_ID))))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/finance/accounts/" + savedId));
    }

    @Test
    void create_withShareToGroupTrue_forwardsFlagToUseCase() throws Exception {
        UUID savedId = UUID.randomUUID();
        UUID groupId = UUID.randomUUID();
        FinanceAccount saved = new FinanceAccount(savedId, groupId, USER_ID,
                FinanceAccount.Type.SECURITIES, "토스증권 일반계좌", null, null, null, null, Instant.now());
        when(financeAccountService.create(any(), anyBoolean(), any(FinanceAccountCommand.class))).thenReturn(saved);

        mockMvc.perform(post("/api/finance/accounts")
                        .param("shareToGroup", "true")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"accountType\":\"SECURITIES\",\"name\":\"토스증권 일반계좌\"}")
                        .with(csrf()).with(authentication(userToken(USER_ID))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.groupId").value(groupId.toString()));

        verify(financeAccountService).create(eq(USER_ID), eq(true), any(FinanceAccountCommand.class));
    }

    @Test
    void create_withNonNumericAccountNo_returns400() throws Exception {
        mockMvc.perform(post("/api/finance/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"accountType\":\"SECURITIES\",\"name\":\"토스증권 일반계좌\",\"accountNo\":\"123-456\"}")
                        .with(csrf()).with(authentication(userToken(USER_ID))))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(financeAccountService);
    }

    @Test
    void create_withNumericAccountNo_returns201() throws Exception {
        UUID savedId = UUID.randomUUID();
        FinanceAccount saved = new FinanceAccount(savedId, null, USER_ID,
                FinanceAccount.Type.SECURITIES, "토스증권 일반계좌", "12345678", null, null, null, Instant.now());
        when(financeAccountService.create(any(), anyBoolean(), any(FinanceAccountCommand.class))).thenReturn(saved);

        mockMvc.perform(post("/api/finance/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"accountType\":\"SECURITIES\",\"name\":\"토스증권 일반계좌\",\"accountNo\":\"12345678\"}")
                        .with(csrf()).with(authentication(userToken(USER_ID))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.accountNo").value("12345678"));
    }

    @Test
    void create_normalizesBlankInstitutionAndOwner_andReturnsThem() throws Exception {
        UUID savedId = UUID.randomUUID();
        FinanceAccount saved = new FinanceAccount(savedId, null, USER_ID,
                FinanceAccount.Type.BANK, "월급통장", null, null, "카카오뱅크", null, Instant.now());
        when(financeAccountService.create(any(), anyBoolean(), any(FinanceAccountCommand.class))).thenReturn(saved);

        mockMvc.perform(post("/api/finance/accounts")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"accountType\":\"BANK\",\"name\":\"월급통장\",\"institution\":\"카카오뱅크\",\"owner\":\"  \"}")
                        .with(csrf()).with(authentication(userToken(USER_ID))))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.institution").value("카카오뱅크"))
                .andExpect(jsonPath("$.owner").value(nullValue()));

        // 공백만 입력된 owner는 null로 정규화돼 유스케이스에 전달된다
        verify(financeAccountService).create(eq(USER_ID), eq(false),
                eq(new FinanceAccountCommand(FinanceAccount.Type.BANK, "월급통장", null, null, "카카오뱅크", null)));
    }

    @Test
    void update_returns200() throws Exception {
        UUID id = UUID.randomUUID();
        FinanceAccount updated = new FinanceAccount(id, null, USER_ID,
                FinanceAccount.Type.BANK, "은행계좌(수정)", null, null, null, null, Instant.now());
        when(financeAccountService.update(any(), any(), any(FinanceAccountCommand.class))).thenReturn(updated);

        mockMvc.perform(put("/api/finance/accounts/{id}", id)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"accountType\":\"BANK\",\"name\":\"은행계좌(수정)\"}")
                        .with(csrf()).with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("은행계좌(수정)"));
    }

    @Test
    void delete_returns204() throws Exception {
        UUID id = UUID.randomUUID();

        mockMvc.perform(delete("/api/finance/accounts/{id}", id)
                        .with(csrf()).with(authentication(userToken(USER_ID))))
                .andExpect(status().isNoContent());

        verify(financeAccountService).delete(id, USER_ID);
    }

    @Test
    void share_returns200WithGroupId() throws Exception {
        UUID id = UUID.randomUUID();
        UUID groupId = UUID.randomUUID();
        FinanceAccount shared = new FinanceAccount(id, groupId, USER_ID,
                FinanceAccount.Type.SECURITIES, "토스증권 일반계좌", null, null, null, null, Instant.now());
        when(financeAccountService.shareToGroup(id, USER_ID)).thenReturn(shared);

        mockMvc.perform(patch("/api/finance/accounts/{id}/share", id)
                        .with(csrf()).with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.groupId").value(groupId.toString()));
    }

    @Test
    void unshare_returns200WithNullGroupId() throws Exception {
        UUID id = UUID.randomUUID();
        FinanceAccount personal = new FinanceAccount(id, null, USER_ID,
                FinanceAccount.Type.SECURITIES, "토스증권 일반계좌", null, null, null, null, Instant.now());
        when(financeAccountService.unshare(id, USER_ID)).thenReturn(personal);

        mockMvc.perform(patch("/api/finance/accounts/{id}/unshare", id)
                        .with(csrf()).with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.groupId").value(nullValue()));
    }

    @Test
    void restore_returns204AndCallsService() throws Exception {
        UUID id = UUID.randomUUID();

        mockMvc.perform(post("/api/finance/accounts/{id}/restore", id)
                        .with(csrf()).with(authentication(userToken(USER_ID))))
                .andExpect(status().isNoContent());

        verify(financeAccountService).restore(id, USER_ID);
    }
}
