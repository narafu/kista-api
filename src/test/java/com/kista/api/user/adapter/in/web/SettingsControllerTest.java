package com.kista.api.user.adapter.in.web;

import tools.jackson.databind.ObjectMapper;
import com.kista.shared.kernel.NotificationChannel;
import com.kista.api.user.application.service.UserSettingsService;
import com.kista.api.user.application.service.UserProfileService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.util.Map;
import java.util.UUID;

import static com.kista.shared.support.WebMvcTestSupport.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.kista.api.ops.adapter.out.persistence.audit.AppErrorLogStore;

@WebMvcTest(SettingsController.class)
@Execution(ExecutionMode.SAME_THREAD)
class SettingsControllerTest {

    @Autowired MockMvc mockMvc;
    @Autowired ObjectMapper objectMapper;
    @MockitoBean AppErrorLogStore appErrorLogStore;
    @MockitoBean UserProfileService userProfileService;
    @MockitoBean UserSettingsService userSettingsService;

    private static final String USER_ID = "00000000-0000-0000-0000-000000000001";

    @Test
    void put_telegram_returns_204_and_calls_usecase() throws Exception {
        Map<String, String> body = Map.of("botToken", "test-token", "chatId", "chat-123");

        mockMvc.perform(put("/api/settings/telegram")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body))
                        .with(csrf()).with(authentication(userToken(UUID.fromString(USER_ID)))))
                .andExpect(status().isNoContent());

        verify(userProfileService).updateTelegram(
                eq(UUID.fromString(USER_ID)), eq("test-token"), eq("chat-123"));
    }

    @Test
    void delete_telegram_returns_204_and_calls_usecase() throws Exception {
        mockMvc.perform(delete("/api/settings/telegram")
                        .with(csrf()).with(authentication(userToken(UUID.fromString(USER_ID)))))
                .andExpect(status().isNoContent());

        verify(userProfileService).removeTelegram(eq(UUID.fromString(USER_ID)));
    }

    @Test
    void updateNotificationChannel_fcm_returns204() throws Exception {
        mockMvc.perform(patch("/api/settings/notification-channel")
                        .with(csrf())
                        .with(authentication(userToken(UUID.fromString(USER_ID))))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"channel\":\"FCM\"}"))
                .andExpect(status().isNoContent());
        verify(userProfileService).updateNotificationChannel(any(), eq(NotificationChannel.FCM));
    }

    @Test
    void updateNotificationChannel_invalidValue_returns400() throws Exception {
        mockMvc.perform(patch("/api/settings/notification-channel")
                        .with(csrf())
                        .with(authentication(userToken(UUID.fromString(USER_ID))))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"channel\":\"INVALID\"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void patchNickname_valid_returns204() throws Exception {
        mockMvc.perform(patch("/api/settings/nickname")
                        .with(csrf()).with(authentication(userToken(UUID.fromString(USER_ID))))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nickname\":\"새닉네임\"}"))
                .andExpect(status().isNoContent());
        verify(userProfileService).updateNickname(eq(UUID.fromString(USER_ID)), eq("새닉네임"));
    }

    @Test
    void patchNickname_blank_returns400() throws Exception {
        mockMvc.perform(patch("/api/settings/nickname")
                        .with(csrf()).with(authentication(userToken(UUID.fromString(USER_ID))))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nickname\":\"   \"}"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void patch_notifications_trading_alert_returns_204() throws Exception {
        mockMvc.perform(patch("/api/settings/notifications/TRADING_ALERT")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\": false}")
                        .with(csrf()).with(authentication(userToken(UUID.fromString(USER_ID)))))
                .andExpect(status().isNoContent());

        verify(userSettingsService).updateNotificationPref(
                any(), argThat(type -> type.name().equals("TRADING_ALERT")), eq(false));
    }

    @Test
    void patch_notifications_unknown_type_returns_400() throws Exception {
        mockMvc.perform(patch("/api/settings/notifications/UNKNOWN_TYPE")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\": false}")
                        .with(csrf()).with(authentication(userToken(UUID.fromString(USER_ID)))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void put_strategy_suggestions_calls_use_case() throws Exception {
        mockMvc.perform(put("/api/settings/strategy-suggestions")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"suggestions\": [\"VR\", \"커스텀전략\"]}")
                        .with(csrf()).with(authentication(userToken(UUID.fromString(USER_ID)))))
                .andExpect(status().isNoContent());

        verify(userSettingsService).updateStrategySuggestions(
                any(), eq(java.util.List.of("VR", "커스텀전략")));
    }

    @Test
    void put_telegram_chatIdOver50Chars_returns400() throws Exception {
        mockMvc.perform(put("/api/settings/telegram")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(Map.of("botToken", "test-token", "chatId", "1".repeat(51))))
                        .with(csrf()).with(authentication(userToken(UUID.fromString(USER_ID)))))
                .andExpect(status().isBadRequest());

        org.mockito.Mockito.verifyNoInteractions(userProfileService);
    }
}
