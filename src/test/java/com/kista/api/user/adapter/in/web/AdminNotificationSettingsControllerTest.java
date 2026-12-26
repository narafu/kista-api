package com.kista.api.user.adapter.in.web;

import com.kista.api.app.RootSecurityPolicy;
import com.kista.api.ops.adapter.out.persistence.audit.AppErrorLogStore;
import com.kista.api.user.application.service.AdminNotificationSettingsService;
import com.kista.api.user.domain.model.AdminNotificationSettings;
import com.kista.shared.kernel.AdminNotificationType;
import com.kista.shared.kernel.NotificationChannel;
import com.kista.shared.platform.security.InternalTokenAuthFilter;
import com.kista.shared.platform.security.JwtAuthFilter;
import com.kista.shared.platform.security.SecurityConfig;
import com.kista.shared.platform.security.TokenBlacklistPort;
import com.kista.shared.support.FixedClockTestConfig;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.util.UUID;

import static com.kista.shared.support.WebMvcTestSupport.adminToken;
import static com.kista.shared.support.WebMvcTestSupport.userTokenWithRole;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AdminNotificationSettingsController.class)
@Import({SecurityConfig.class, RootSecurityPolicy.class, JwtAuthFilter.class, FixedClockTestConfig.class, InternalTokenAuthFilter.class})
@Execution(ExecutionMode.SAME_THREAD)
class AdminNotificationSettingsControllerTest {

    private static final UUID ADMIN_ID = UUID.fromString("00000000-0000-0000-0000-000000000002");
    private static final String BASE = "/api/admin/notification-settings";

    @Autowired MockMvc mockMvc;
    @MockitoBean AdminNotificationSettingsService service;
    @MockitoBean JwtDecoder jwtDecoder;
    @MockitoBean TokenBlacklistPort tokenBlacklistPort;
    @MockitoBean AppErrorLogStore appErrorLogStore;

    @Test
    void 조회는_봇_토큰과_채팅_ID를_싣지_않는다() throws Exception {
        when(service.get(ADMIN_ID)).thenReturn(AdminNotificationSettings.defaultFor(ADMIN_ID)
                .withTelegram("secret-token", "secret-chat", "admin_bot").withType(AdminNotificationType.SYSTEM, false));
        when(service.noReachableAdmin()).thenReturn(true);

        String body = call("GET", "", null)
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.channel").value("ALL"))
                .andExpect(jsonPath("$.hasTelegram").value(true))
                .andExpect(jsonPath("$.telegramBotUsername").value("admin_bot"))
                .andExpect(jsonPath("$.types.length()").value(3))
                .andExpect(jsonPath("$.types.ERROR").value(true))
                .andExpect(jsonPath("$.types.SIGNUP").value(true))
                .andExpect(jsonPath("$.types.SYSTEM").value(false))
                .andExpect(jsonPath("$.noReachableAdmin").value(true))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("secret-token", "secret-chat");
    }

    @Test
    void 변경은_로그인한_관리자의_설정에_적용한다() throws Exception {
        call("PUT", "/telegram", "{\"botToken\":\"token\",\"chatId\":\"chat\"}").andExpect(status().isNoContent());
        verify(service).updateTelegram(ADMIN_ID, "token", "chat");

        call("DELETE", "/telegram", null).andExpect(status().isNoContent());
        verify(service).removeTelegram(ADMIN_ID);

        call("PATCH", "/channel", "{\"channel\":\"FCM\"}").andExpect(status().isNoContent());
        verify(service).updateChannel(ADMIN_ID, NotificationChannel.FCM);

        call("PATCH", "/types/SYSTEM", "{\"enabled\":false}").andExpect(status().isNoContent());
        verify(service).updateType(ADMIN_ID, AdminNotificationType.SYSTEM, false);
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "/types/NOPE   | {\"enabled\":true}",
            "/types/SYSTEM | {}",
            "/channel      | {\"channel\":\"NOPE\"}"
    })
    void 잘못된_값은_400이다(String path, String body) throws Exception {
        call("PATCH", path, body).andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }

    @Test
    void 빈_봇_정보는_칸별_오류로_알린다() throws Exception {
        call("PUT", "/telegram", "{\"botToken\":\"\",\"chatId\":\"\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors[?(@.field == 'botToken')]").isNotEmpty())
                .andExpect(jsonPath("$.fieldErrors[?(@.field == 'chatId')]").isNotEmpty());
        verifyNoInteractions(service);
    }

    @ParameterizedTest
    @CsvSource({"GET, ''", "PUT, /telegram", "DELETE, /telegram", "PATCH, /channel", "PATCH, /types/SYSTEM"})
    void 관리자가_아니면_403이다(String method, String path) throws Exception {
        call(method, path, "{}", userTokenWithRole(ADMIN_ID)).andExpect(status().isForbidden());
        verifyNoInteractions(service);
    }

    private ResultActions call(String method, String path, String body) throws Exception {
        return call(method, path, body, adminToken(ADMIN_ID));
    }

    private ResultActions call(String method, String path, String body, UsernamePasswordAuthenticationToken token) throws Exception {
        var request = request(HttpMethod.valueOf(method), BASE + path).with(authentication(token));
        if (body != null) request.contentType(MediaType.APPLICATION_JSON).content(body);
        return mockMvc.perform(request);
    }
}
