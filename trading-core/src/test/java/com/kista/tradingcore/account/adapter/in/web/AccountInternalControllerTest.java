package com.kista.tradingcore.account.adapter.in.web;

import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.account.domain.model.Account;
import com.kista.shared.kernel.Broker;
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

import java.time.Instant;
import com.kista.tradingcore.account.domain.model.AccountPageQuery;
import java.util.List;
import java.util.UUID;

import static org.mockito.BDDMockito.given;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AccountInternalController.class)
@Import({SecurityConfig.class, JwtAuthFilter.class, InternalTokenAuthFilter.class})
@TestPropertySource(properties = "internal.api.token=test-internal-token")
@Execution(ExecutionMode.SAME_THREAD)
class AccountInternalControllerTest {

    @Autowired MockMvc mockMvc;

    @MockitoBean JwtDecoder jwtDecoder;
    @MockitoBean TokenBlacklistPort tokenBlacklistPort; // JwtAuthFilter 블랙리스트 체크 의존성
    @MockitoBean AccountPort accountPort;

    private static final String VALID_TOKEN = "test-internal-token";

    @Test
    void 계좌_목록을_from_to_없이_조회하면_전체를_반환한다() throws Exception {
        UUID accountId = UUID.randomUUID();
        given(accountPort.findPage(new AccountPageQuery(null, null, null, null, null, null, null, null))).willReturn(List.of(mockAccount(accountId)));

        mockMvc.perform(get("/api/internal/accounts")
                        .header("X-Internal-Token", VALID_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(accountId.toString()));
    }

    @Test
    void 필터_커서_limit과_KST_날짜_구간을_조회_조건으로_넘긴다() throws Exception {
        UUID userId = UUID.randomUUID();
        UUID cursorId = UUID.randomUUID();
        // 7/1~7/2 KST 양끝 포함 → [6/30 15:00Z, 7/2 15:00Z)
        given(accountPort.findPage(new AccountPageQuery(userId, com.kista.shared.kernel.Broker.TOSS,
                com.kista.shared.kernel.StrategyType.INFINITE,
                java.time.Instant.parse("2026-06-30T15:00:00Z"), java.time.Instant.parse("2026-07-02T15:00:00Z"),
                java.time.Instant.parse("2026-07-01T01:02:03.123456Z"), cursorId, 51)))
                .willReturn(List.of(mockAccount(userId)));

        mockMvc.perform(get("/api/internal/accounts").header("X-Internal-Token", VALID_TOKEN)
                        .param("from", "2026-07-01").param("to", "2026-07-02").param("userId", userId.toString())
                        .param("broker", "TOSS").param("strategyType", "INFINITE")
                        .param("cursorCreatedAt", "2026-07-01T01:02:03.123456Z").param("cursorId", cursorId.toString())
                        .param("limit", "51"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(userId.toString()));
    }

    @Test
    void 내부_토큰이_없으면_401을_반환한다() throws Exception {
        mockMvc.perform(get("/api/internal/accounts"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void 전체_계좌_수를_조회한다() throws Exception {
        given(accountPort.countAll()).willReturn(7L);

        mockMvc.perform(get("/api/internal/accounts/count")
                        .header("X-Internal-Token", VALID_TOKEN))
                .andExpect(status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.content().string("7"));
    }

    private Account mockAccount(UUID id) {
        return new Account(id, UUID.randomUUID(), "테스트계좌", "74420614-01",
                "key", "secret", null, Broker.TOSS, Instant.parse("2026-07-01T00:00:00Z"), null);
    }
}
