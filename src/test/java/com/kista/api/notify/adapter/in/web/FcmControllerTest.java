package com.kista.api.notify.adapter.in.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.UUID;

import static com.kista.shared.support.WebMvcTestSupport.*;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.kista.api.notify.adapter.out.persistence.FcmDeviceTokenStore;
import com.kista.api.ops.adapter.out.persistence.audit.AppErrorLogStore;

@WebMvcTest(FcmController.class)
@Execution(ExecutionMode.SAME_THREAD)
class FcmControllerTest {

    @Autowired MockMvc mockMvc;
    @MockitoBean AppErrorLogStore appErrorLogStore;
    @MockitoBean FcmDeviceTokenStore fcmDeviceTokenStore;

    static final UUID USER_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Test
    void registerToken_returns204() throws Exception {
        mockMvc.perform(post("/api/fcm/tokens")
                        .with(csrf())
                        .with(authentication(userToken(USER_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"token\":\"fcm-token-abc\",\"platform\":\"WEB\"}"))
                .andExpect(status().isNoContent());
        verify(fcmDeviceTokenStore).save(eq(USER_ID), eq("fcm-token-abc"), eq("WEB"));
    }

    @Test
    void unregisterToken_returns204() throws Exception {
        mockMvc.perform(delete("/api/fcm/tokens/fcm-token-abc")
                        .with(csrf())
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isNoContent());
        verify(fcmDeviceTokenStore).delete(eq(USER_ID), eq("fcm-token-abc"));
    }
}
