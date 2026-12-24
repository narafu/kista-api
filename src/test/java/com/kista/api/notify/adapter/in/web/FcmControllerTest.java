package com.kista.api.notify.adapter.in.web;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.UUID;

import static com.kista.shared.support.WebMvcTestSupport.*;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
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

    @Test
    void FID를_옛_토큰과_함께_등록한다() throws Exception {
        registerInstallation("{\"fid\":\"fid-1\",\"platform\":\"WEB\",\"replacedToken\":\"old-token\"}")
                .andExpect(status().isNoContent());
        verify(fcmDeviceTokenStore).saveInstallation(USER_ID, "fid-1", "WEB", "old-token");
    }

    @Test
    void 옛_토큰_없이도_FID를_등록한다() throws Exception {
        registerInstallation("{\"fid\":\"fid-1\",\"platform\":\"WEB\"}").andExpect(status().isNoContent());
        verify(fcmDeviceTokenStore).saveInstallation(USER_ID, "fid-1", "WEB", null);
    }

    @Test
    void 비었거나_너무_긴_FID는_400() throws Exception {
        registerInstallation("{\"fid\":\" \",\"platform\":\"WEB\"}").andExpect(status().isBadRequest());
        registerInstallation("{\"fid\":\"" + "a".repeat(65) + "\",\"platform\":\"WEB\"}").andExpect(status().isBadRequest());
        verifyNoInteractions(fcmDeviceTokenStore);
    }

    @Test
    void FID를_삭제한다() throws Exception {
        mockMvc.perform(delete("/api/fcm/installations/fid-1")
                        .with(csrf())
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isNoContent());
        verify(fcmDeviceTokenStore).deleteInstallation(USER_ID, "fid-1");
    }

    private ResultActions registerInstallation(String body) throws Exception {
        return mockMvc.perform(post("/api/fcm/installations")
                .with(csrf())
                .with(authentication(userToken(USER_ID)))
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }
}
