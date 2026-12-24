package com.kista.api.user.adapter.in.web;

import com.kista.api.user.adapter.in.web.security.RefreshTokenCookieHelper;
import com.kista.api.user.application.service.ConsentService;
import com.kista.api.user.application.service.SignupCanceller;
import com.kista.api.user.domain.model.ConsentItem;
import com.kista.api.user.domain.model.ConsentVersionChangedException;
import com.kista.api.user.domain.model.SignupNotCancellableException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.List;
import java.util.UUID;

import static com.kista.shared.support.WebMvcTestSupport.userToken;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(ConsentController.class)
@Import(RefreshTokenCookieHelper.class)
@Execution(ExecutionMode.SAME_THREAD)
class ConsentControllerTest {

    private static final UUID USER_ID = UUID.randomUUID();

    @Autowired MockMvc mockMvc;
    @MockitoBean ConsentService consentService;
    @MockitoBean SignupCanceller signupCanceller;
    @MockitoBean JwtDecoder jwtDecoder;

    @Test
    void 동의하면_204() throws Exception {
        agree("{\"items\":[\"AGE_OVER_14\",\"TERMS\",\"PRIVACY\"]}").andExpect(status().isNoContent());

        verify(consentService).agree(USER_ID, "2027-03-01", List.of(ConsentItem.AGE_OVER_14, ConsentItem.TERMS, ConsentItem.PRIVACY));
    }

    @Test
    void 본문이_잘못되면_400() throws Exception {
        for (String body : List.of("{}", "{\"items\":[null]}", "{\"items\":[\"UNKNOWN\"]}")) {
            agree(body).andExpect(status().isBadRequest());
        }
        verifyNoInteractions(consentService);
    }

    // 시행 전이면 currentVersion이 null로 내려간다 — 키가 빠지지 않는다(ui 계약)
    @Test
    void 버전이_바뀌었으면_409와_현재_버전() throws Exception {
        doThrow(new ConsentVersionChangedException("v2")).when(consentService).agree(any(), eq("2027-03-01"), any());
        agree("{\"items\":[]}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONSENT_VERSION_CHANGED")).andExpect(jsonPath("$.currentVersion").value("v2"));

        doThrow(new ConsentVersionChangedException(null)).when(consentService).agree(any(), eq("2027-03-01"), any());
        agree("{\"items\":[]}").andExpect(status().isConflict())
                .andExpect(content().string(containsString("\"currentVersion\":null"))).andExpect(jsonPath("$.currentVersion").value(nullValue()));
    }

    @Test
    void 가입_취소는_204와_RT_쿠키_삭제() throws Exception {
        cancel().andExpect(status().isNoContent())
                .andExpect(header().string(HttpHeaders.SET_COOKIE, containsString("Max-Age=0")));

        verify(signupCanceller).cancel(USER_ID);
    }

    @Test
    void 취소할_수_없으면_409이고_쿠키는_남긴다() throws Exception {
        doThrow(new SignupNotCancellableException()).when(signupCanceller).cancel(USER_ID);

        cancel().andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("SIGNUP_NOT_CANCELLABLE"))
                .andExpect(header().doesNotExist(HttpHeaders.SET_COOKIE));
    }

    private ResultActions agree(String body) throws Exception {
        return mockMvc.perform(put("/api/auth/consents/2027-03-01").with(csrf()).with(authentication(userToken(USER_ID)))
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private ResultActions cancel() throws Exception {
        return mockMvc.perform(delete("/api/auth/signup").with(csrf()).with(authentication(userToken(USER_ID))));
    }
}
