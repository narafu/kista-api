package com.kista.api.finance.adapter.in.web;

import com.kista.api.finance.domain.model.MonthlyClosing;
import com.kista.api.finance.application.service.MonthlyClosingService;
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
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(MonthlyClosingController.class)
@Execution(ExecutionMode.SAME_THREAD)
class MonthlyClosingControllerTest {

    @Autowired MockMvc mockMvc;

    @MockitoBean AppErrorLogStore appErrorLogStore;
    @MockitoBean MonthlyClosingService monthlyClosingService;

    private static final UUID USER_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");

    @Test
    void list_returns200() throws Exception {
        UUID groupId = UUID.randomUUID();
        MonthlyClosing closing = new MonthlyClosing(UUID.randomUUID(), groupId, USER_ID,
                "2026-08", true, Instant.now(), Instant.now());
        when(monthlyClosingService.list(any())).thenReturn(List.of(closing));

        mockMvc.perform(get("/api/finance/monthly-closings")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].month").value("2026-08"))
                .andExpect(jsonPath("$.items[0].groupId").value(groupId.toString()));
    }

    // 개인 마감 행은 groupId=null이 응답에 명시적으로 실려야 한다(생략 아님) — 클라이언트가
    // 개인/그룹 행 출처를 구분하는 근거
    @Test
    void list_personalClosing_groupIdIsNull() throws Exception {
        MonthlyClosing personal = new MonthlyClosing(UUID.randomUUID(), null, USER_ID,
                "2026-08", true, Instant.now(), Instant.now());
        when(monthlyClosingService.list(any())).thenReturn(List.of(personal));

        mockMvc.perform(get("/api/finance/monthly-closings")
                        .with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].groupId").value(org.hamcrest.Matchers.nullValue()));
    }

    // PATCH /{month}로 상태 전이한다 — plan §6에서 구 AssetMonthlyCheck의 PUT을 의도적으로 PATCH로 바꾼 지점.
    // @PatchMapping이 @PutMapping으로 회귀하면 이 테스트는 405로 실패한다.
    @Test
    void setCompleted_patch_returns200() throws Exception {
        MonthlyClosing closing = new MonthlyClosing(UUID.randomUUID(), UUID.randomUUID(), USER_ID,
                "2026-08", true, Instant.now(), Instant.now());
        when(monthlyClosingService.setCompleted(eq(USER_ID), eq("2026-08"), eq(true)))
                .thenReturn(closing);

        mockMvc.perform(patch("/api/finance/monthly-closings/{month}", "2026-08")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"completed\":true}")
                        .with(csrf()).with(authentication(userToken(USER_ID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.month").value("2026-08"))
                .andExpect(jsonPath("$.completed").value(true));
    }

    // 값이 빠진 본문이 "완료 해제"로 읽히면 마감이 조용히 풀린다
    @Test
    void setCompleted_withoutCompleted_returns400() throws Exception {
        mockMvc.perform(patch("/api/finance/monthly-closings/{month}", "2026-08")
                        .contentType(MediaType.APPLICATION_JSON).content("{}")
                        .with(csrf()).with(authentication(userToken(USER_ID))))
                .andExpect(status().isBadRequest());

        org.mockito.Mockito.verifyNoInteractions(monthlyClosingService);
    }
}
