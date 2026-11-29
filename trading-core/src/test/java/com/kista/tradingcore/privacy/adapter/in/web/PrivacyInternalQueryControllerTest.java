package com.kista.tradingcore.privacy.adapter.in.web;

import com.kista.tradingcore.privacy.application.port.output.PrivacyTradePort;
import com.kista.tradingcore.privacy.domain.model.PrivacyBasePageQuery;
import com.kista.tradingcore.privacy.domain.model.PrivacyTradeBaseView;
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

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(PrivacyInternalQueryController.class)
@Import({SecurityConfig.class, JwtAuthFilter.class, InternalTokenAuthFilter.class})
@TestPropertySource(properties = "internal.api.token=test-internal-token")
@Execution(ExecutionMode.SAME_THREAD)
class PrivacyInternalQueryControllerTest {

    @Autowired MockMvc mockMvc;

    @MockitoBean JwtDecoder jwtDecoder;
    @MockitoBean TokenBlacklistPort tokenBlacklistPort; // JwtAuthFilter 블랙리스트 체크 의존성
    @MockitoBean PrivacyTradePort privacyTradePort;

    private static final String VALID_TOKEN = "test-internal-token";

    @Test
    void listTradeBases_인증없이_요청하면_401() throws Exception {
        mockMvc.perform(get("/api/internal/privacy/trade-bases")
                        .param("fromReleaseDate", "2026-01-01"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void listTradeBases_파라미터를_조회조건으로_넘기고_플래그를_응답한다() throws Exception {
        UUID baseId = UUID.randomUUID();
        UUID cursorId = UUID.randomUUID();
        var view = new PrivacyTradeBaseView(baseId, LocalDate.of(2026, 6, 10), "SOXL", new BigDecimal("10000"),
                BigDecimal.ZERO, null, 0, List.of(), true, false);
        given(privacyTradePort.findPageForAdmin(any())).willReturn(List.of(view));

        mockMvc.perform(get("/api/internal/privacy/trade-bases")
                        .header("X-Internal-Token", VALID_TOKEN)
                        .param("fromReleaseDate", "2026-01-01")
                        .param("toReleaseDate", "2026-12-31")
                        .param("sinceYearlyReset", "true")
                        .param("cursorDate", "2026-06-11")
                        .param("cursorId", cursorId.toString())
                        .param("limit", "51"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].cycleBoundary").value(true))
                .andExpect(jsonPath("$[0].yearlyReset").value(false));

        verify(privacyTradePort).findPageForAdmin(new PrivacyBasePageQuery(
                LocalDate.of(2026, 1, 1), LocalDate.of(2026, 12, 31), true, LocalDate.of(2026, 6, 11), cursorId, 51));
    }

    @Test
    void listTradeBases_파라미터_없이도_200이고_전량_조건이다() throws Exception {
        given(privacyTradePort.findPageForAdmin(any())).willReturn(List.of());

        mockMvc.perform(get("/api/internal/privacy/trade-bases")
                        .header("X-Internal-Token", VALID_TOKEN))
                .andExpect(status().isOk());

        verify(privacyTradePort).findPageForAdmin(new PrivacyBasePageQuery(null, null, false, null, null, null));
    }
}
