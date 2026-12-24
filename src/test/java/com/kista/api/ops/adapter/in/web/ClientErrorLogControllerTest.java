package com.kista.api.ops.adapter.in.web;

import com.kista.api.notify.application.port.output.NotifyPort;
import com.kista.api.ops.adapter.out.persistence.audit.AppErrorLogStore;
import com.kista.shared.platform.security.InternalTokenAuthFilter;
import com.kista.shared.platform.security.JwtAuthFilter;
import com.kista.shared.platform.security.SecurityConfig;
import com.kista.shared.platform.security.TokenBlacklistPort;
import com.kista.shared.support.FixedClockTestConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import com.kista.api.app.RootSecurityPolicy;

import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(ClientErrorLogController.class)
@Import({SecurityConfig.class, RootSecurityPolicy.class, JwtAuthFilter.class, InternalTokenAuthFilter.class, FixedClockTestConfig.class})
@Execution(ExecutionMode.SAME_THREAD)
class ClientErrorLogControllerTest {

    @Autowired MockMvc mockMvc;
    @MockitoBean AppErrorLogStore appErrorLogStore;
    @MockitoBean NotifyPort notifyPort;
    @MockitoBean JwtDecoder jwtDecoder;
    @MockitoBean TokenBlacklistPort tokenBlacklistPort;

    @Test
    void log_isPublicAndReturns204() throws Exception {
        mockMvc.perform(post("/api/client-errors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"errorType":"TypeError","message":"boom","stackTrace":"at foo()","context":{"pathname":"/login"}}
                                """))
                .andExpect(status().isNoContent());

        verify(appErrorLogStore).save(eq("TypeError"), eq("boom"), eq("at foo()"), eq(Map.of("pathname", "/login")));
    }

    @Test
    void log_missingErrorType_returns400() throws Exception {
        mockMvc.perform(post("/api/client-errors")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest());
    }

    // 익명 경로라 context로 큰 본문을 저장시키지 못하게 한다
    @Test
    void log_contextOverLimit_returns400AndDoesNotSave() throws Exception {
        String tooMany = IntStream.rangeClosed(1, 21).mapToObj(i -> "\"k" + i + "\":\"v\"").collect(Collectors.joining(","));
        String longKey = "\"" + "k".repeat(101) + "\":\"v\"";
        String longValue = "\"k\":\"" + "v".repeat(501) + "\"";

        for (String context : new String[]{tooMany, longKey, longValue}) {
            postContext(context).andExpect(status().isBadRequest());
        }
        verifyNoInteractions(appErrorLogStore);
    }

    @Test
    void log_contextAtLimit_isSaved() throws Exception {
        String context = IntStream.rangeClosed(1, 20)
                .mapToObj(i -> "\"" + "k".repeat(98) + (i + 10) + "\":\"" + "v".repeat(500) + "\"").collect(Collectors.joining(","));

        postContext(context).andExpect(status().isNoContent());
        verify(appErrorLogStore).save(eq("TypeError"), isNull(), isNull(), argThat(saved -> saved.size() == 20));
    }

    private ResultActions postContext(String context) throws Exception {
        return mockMvc.perform(post("/api/client-errors")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"errorType\":\"TypeError\",\"context\":{" + context + "}}"));
    }

    // 저장 실패 시 호출부가 여전히 204를 반환하는지는 AppErrorLogStoreTest(격리 계약 실제 구현체)가 검증 —
    // 여기서 mock AppErrorLogStore에 doThrow를 걸어 검증하던 방식은 저장소 계약(절대 던지지 않음)과 모순돼 제거
}
