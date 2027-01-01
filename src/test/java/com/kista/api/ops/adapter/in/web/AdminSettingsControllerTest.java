package com.kista.api.ops.adapter.in.web;

import com.kista.shared.platform.security.InternalTokenAuthFilter;
import com.kista.shared.platform.security.JwtAuthFilter;
import com.kista.shared.platform.security.SecurityConfig;
import com.kista.api.ops.domain.model.BenchmarkFieldSettings;
import com.kista.api.ops.domain.model.BenchmarkSettings;
import com.kista.api.benchmark.domain.model.EtfBenchmarkSymbol;
import com.kista.api.ops.domain.model.RuntimeSettings;
import com.kista.api.ops.application.service.AdminSettingsService;
import com.kista.shared.platform.security.TokenBlacklistPort;
import com.kista.api.ops.application.port.output.AppErrorLogPort;
import com.kista.shared.kernel.Broker;
import com.kista.tradingcore.broker.domain.model.BrokerSettings;
import org.junit.jupiter.api.BeforeEach;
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

import java.util.List;
import java.util.UUID;
import com.kista.api.app.RootSecurityPolicy;

import static com.kista.api.ops.domain.model.RuntimeSettingsFixtures.withApproval;
import static com.kista.shared.support.WebMvcTestSupport.adminToken;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@WebMvcTest(AdminSettingsController.class)
@Import({SecurityConfig.class, RootSecurityPolicy.class, JwtAuthFilter.class, InternalTokenAuthFilter.class})
@Execution(ExecutionMode.SAME_THREAD)
class AdminSettingsControllerTest {

    private static final UUID ADMIN_ID = UUID.fromString("00000000-0000-0000-0000-000000000002");

    @Autowired MockMvc mockMvc;
    @MockitoBean AdminSettingsService adminSettingsService; // 관리자 설정 유스케이스 대역
    @MockitoBean JwtDecoder jwtDecoder;
    @MockitoBean TokenBlacklistPort tokenBlacklistPort;
    @MockitoBean AppErrorLogPort appErrorLogPort;

    @BeforeEach
    void stubCurrentSettings() {
        // PUT은 누락 증권사 키 보존을 위해 현재 정책을 먼저 읽는다
        when(adminSettingsService.getSettings()).thenReturn(RuntimeSettings.defaults());
    }

    @Test
    void getSettings_returnsTypedSettingsForAdmin() throws Exception {
        when(adminSettingsService.getSettings()).thenReturn(RuntimeSettings.defaults());

        mockMvc.perform(get("/api/admin/settings").with(authentication(adminToken(ADMIN_ID))))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.auth.approvalRequired").value(true))
                .andExpect(jsonPath("$.brokers.MERITZ.enabled").value(false))
                .andExpect(jsonPath("$.strategies.INFINITE.fields.divisionCount.defaultValue").value(20))
                .andExpect(jsonPath("$.strategies.INFINITE.ticker").doesNotExist()) // 필드 정책은 fields 아래에만
                .andExpect(jsonPath("$.strategies.PRIVACY.fields.length()").value(1)) // 적용 안 되는 필드는 생략
                .andExpect(jsonPath("$.benchmarks.etf.defaultValue").value("SPY"));
    }

    @Test
    void putSettings_validatesWholePayloadBeforeCallingUseCase() throws Exception {
        mockMvc.perform(put("/api/admin/settings")
                        .with(authentication(adminToken(ADMIN_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"auth":{"approvalRequired":false},"brokers":{},"strategies":{}}
                                """))
                .andExpect(status().isBadRequest());

        verify(adminSettingsService, never()).updateSettings(any(), any(), anyBoolean());
    }

    @Test
    void putSettings_savesCompletePayload() throws Exception {
        RuntimeSettings updated = withApproval(RuntimeSettings.defaults(), false);
        when(adminSettingsService.updateSettings(eq(ADMIN_ID), any(), eq(false))).thenReturn(updated);

        mockMvc.perform(put("/api/admin/settings")
                        .with(authentication(adminToken(ADMIN_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "auth":{"approvalRequired":false},
                                  "brokers":{"MERITZ":{"enabled":false},"TOSS":{"enabled":true},"MOCK":{"enabled":true}},
                                  "strategies":{
                                    "INFINITE":{"enabled":true,"fields":{"ticker":{"customizable":true,"allowedValues":["MAGX","USD","TQQQ","SOXL"],"defaultValue":"SOXL"},"divisionCount":{"customizable":true,"allowedValues":[20,30,40],"defaultValue":20}}},
                                    "PRIVACY":{"enabled":true,"fields":{"ticker":{"customizable":false,"allowedValues":["SOXL"],"defaultValue":"SOXL"}}},
                                    "VR":{"enabled":true,"fields":{"ticker":{"customizable":false,"allowedValues":["TQQQ"],"defaultValue":"TQQQ"},"recurringMode":{"customizable":true,"allowedValues":["DEPOSIT","HOLD","WITHDRAW"],"defaultValue":"HOLD"},"bandWidth":{"customizable":true,"allowedValues":[10,15,20],"defaultValue":15},"intervalWeeks":{"customizable":true,"allowedValues":[1,2,4],"defaultValue":2}}},
                                    "DCA":{"enabled":false,"fields":{"ticker":{"customizable":true,"allowedValues":["UPRO","QLD","BITO","EETH"],"defaultValue":"UPRO"}}}
                                  }
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.auth.approvalRequired").value(false));

        verify(adminSettingsService).updateSettings(ADMIN_ID, updated, false);
    }

    @Test
    void putSettings_savesProvidedBenchmarks() throws Exception {
        BenchmarkSettings customBenchmarks = new BenchmarkSettings(
                new BenchmarkFieldSettings<>(List.of(EtfBenchmarkSymbol.SPY, EtfBenchmarkSymbol.QQQ), EtfBenchmarkSymbol.QQQ));
        RuntimeSettings updated = RuntimeSettings.defaults().withBenchmarks(customBenchmarks);
        when(adminSettingsService.updateSettings(eq(ADMIN_ID), any(), eq(true))).thenReturn(updated);

        mockMvc.perform(put("/api/admin/settings")
                        .with(authentication(adminToken(ADMIN_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "auth":{"approvalRequired":true},
                                  "brokers":{"MERITZ":{"enabled":false},"TOSS":{"enabled":true},"MOCK":{"enabled":true}},
                                  "strategies":{
                                    "INFINITE":{"enabled":true,"fields":{"ticker":{"customizable":true,"allowedValues":["MAGX","USD","TQQQ","SOXL"],"defaultValue":"SOXL"},"divisionCount":{"customizable":true,"allowedValues":[20,30,40],"defaultValue":20}}},
                                    "PRIVACY":{"enabled":true,"fields":{"ticker":{"customizable":false,"allowedValues":["SOXL"],"defaultValue":"SOXL"}}},
                                    "VR":{"enabled":true,"fields":{"ticker":{"customizable":false,"allowedValues":["TQQQ"],"defaultValue":"TQQQ"},"recurringMode":{"customizable":true,"allowedValues":["DEPOSIT","HOLD","WITHDRAW"],"defaultValue":"HOLD"},"bandWidth":{"customizable":true,"allowedValues":[10,15,20],"defaultValue":15},"intervalWeeks":{"customizable":true,"allowedValues":[1,2,4],"defaultValue":2}}},
                                    "DCA":{"enabled":false,"fields":{"ticker":{"customizable":true,"allowedValues":["UPRO","QLD","BITO","EETH"],"defaultValue":"UPRO"}}}
                                  },
                                  "benchmarks": {"etf": {"allowedValues": ["SPY", "QQQ"], "defaultValue": "QQQ"}}
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"));

        verify(adminSettingsService).updateSettings(ADMIN_ID, updated, true);
    }

    @Test
    void putSettings_rejectsFixedRecurringModeOtherThanHold() throws Exception {
        mockMvc.perform(put("/api/admin/settings")
                        .with(authentication(adminToken(ADMIN_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "auth":{"approvalRequired":true},
                                  "brokers":{"MERITZ":{"enabled":false},"TOSS":{"enabled":true},"MOCK":{"enabled":true}},
                                  "strategies":{
                                    "INFINITE":{"enabled":true,"fields":{"ticker":{"customizable":true,"allowedValues":["MAGX","USD","TQQQ","SOXL"],"defaultValue":"SOXL"},"divisionCount":{"customizable":true,"allowedValues":[20,30,40],"defaultValue":20}}},
                                    "PRIVACY":{"enabled":true,"fields":{"ticker":{"customizable":false,"allowedValues":["SOXL"],"defaultValue":"SOXL"}}},
                                    "VR":{"enabled":true,"fields":{"ticker":{"customizable":false,"allowedValues":["TQQQ"],"defaultValue":"TQQQ"},"recurringMode":{"customizable":false,"allowedValues":["DEPOSIT"],"defaultValue":"DEPOSIT"},"bandWidth":{"customizable":true,"allowedValues":[10,15,20],"defaultValue":15},"intervalWeeks":{"customizable":true,"allowedValues":[1,2,4],"defaultValue":2}}},
                                    "DCA":{"enabled":false,"fields":{"ticker":{"customizable":true,"allowedValues":["UPRO","QLD","BITO","EETH"],"defaultValue":"UPRO"}}}
                                  }
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.length()").value(1))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("strategies[VR].fields.recurringMode"))
                .andExpect(jsonPath("$.fieldErrors[0].detail").value("변경 불가 recurringMode는 HOLD만 허용하고 기본값으로 가져야 합니다."));

        verify(adminSettingsService, never()).updateSettings(any(), any(), anyBoolean());
    }

    @Test
    void putSettings_rejectsNonPositiveDivisionCount() throws Exception {
        mockMvc.perform(put("/api/admin/settings")
                        .with(authentication(adminToken(ADMIN_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "auth":{"approvalRequired":true},
                                  "brokers":{"MERITZ":{"enabled":false},"TOSS":{"enabled":true},"MOCK":{"enabled":true}},
                                  "strategies":{
                                    "INFINITE":{"enabled":true,"fields":{"ticker":{"customizable":true,"allowedValues":["MAGX","USD","TQQQ","SOXL"],"defaultValue":"SOXL"},"divisionCount":{"customizable":true,"allowedValues":[0,20,30],"defaultValue":20}}},
                                    "PRIVACY":{"enabled":true,"fields":{"ticker":{"customizable":false,"allowedValues":["SOXL"],"defaultValue":"SOXL"}}},
                                    "VR":{"enabled":true,"fields":{"ticker":{"customizable":false,"allowedValues":["TQQQ"],"defaultValue":"TQQQ"},"recurringMode":{"customizable":true,"allowedValues":["DEPOSIT","HOLD","WITHDRAW"],"defaultValue":"HOLD"},"bandWidth":{"customizable":true,"allowedValues":[10,15,20],"defaultValue":15},"intervalWeeks":{"customizable":true,"allowedValues":[1,2,4],"defaultValue":2}}},
                                    "DCA":{"enabled":false,"fields":{"ticker":{"customizable":true,"allowedValues":["UPRO","QLD","BITO","EETH"],"defaultValue":"UPRO"}}}
                                  }
                                }
                                """))
                .andExpect(status().isBadRequest());

        verify(adminSettingsService, never()).updateSettings(any(), any(), anyBoolean());
    }

    @Test
    void putSettings_rejectsNonPositiveBandWidth() throws Exception {
        mockMvc.perform(put("/api/admin/settings")
                        .with(authentication(adminToken(ADMIN_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "auth":{"approvalRequired":true},
                                  "brokers":{"MERITZ":{"enabled":false},"TOSS":{"enabled":true},"MOCK":{"enabled":true}},
                                  "strategies":{
                                    "INFINITE":{"enabled":true,"fields":{"ticker":{"customizable":true,"allowedValues":["MAGX","USD","TQQQ","SOXL"],"defaultValue":"SOXL"},"divisionCount":{"customizable":true,"allowedValues":[20,30,40],"defaultValue":20}}},
                                    "PRIVACY":{"enabled":true,"fields":{"ticker":{"customizable":false,"allowedValues":["SOXL"],"defaultValue":"SOXL"}}},
                                    "VR":{"enabled":true,"fields":{"ticker":{"customizable":false,"allowedValues":["TQQQ"],"defaultValue":"TQQQ"},"recurringMode":{"customizable":true,"allowedValues":["DEPOSIT","HOLD","WITHDRAW"],"defaultValue":"HOLD"},"bandWidth":{"customizable":true,"allowedValues":[0,10,15],"defaultValue":10},"intervalWeeks":{"customizable":true,"allowedValues":[1,2,4],"defaultValue":2}}},
                                    "DCA":{"enabled":false,"fields":{"ticker":{"customizable":true,"allowedValues":["UPRO","QLD","BITO","EETH"],"defaultValue":"UPRO"}}}
                                  }
                                }
                                """))
                .andExpect(status().isBadRequest());

        verify(adminSettingsService, never()).updateSettings(any(), any(), anyBoolean());
    }

    @Test
    void putSettings_rejectsNonPositiveIntervalWeeks() throws Exception {
        mockMvc.perform(put("/api/admin/settings")
                        .with(authentication(adminToken(ADMIN_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "auth":{"approvalRequired":true},
                                  "brokers":{"MERITZ":{"enabled":false},"TOSS":{"enabled":true},"MOCK":{"enabled":true}},
                                  "strategies":{
                                    "INFINITE":{"enabled":true,"fields":{"ticker":{"customizable":true,"allowedValues":["MAGX","USD","TQQQ","SOXL"],"defaultValue":"SOXL"},"divisionCount":{"customizable":true,"allowedValues":[20,30,40],"defaultValue":20}}},
                                    "PRIVACY":{"enabled":true,"fields":{"ticker":{"customizable":false,"allowedValues":["SOXL"],"defaultValue":"SOXL"}}},
                                    "VR":{"enabled":true,"fields":{"ticker":{"customizable":false,"allowedValues":["TQQQ"],"defaultValue":"TQQQ"},"recurringMode":{"customizable":true,"allowedValues":["DEPOSIT","HOLD","WITHDRAW"],"defaultValue":"HOLD"},"bandWidth":{"customizable":true,"allowedValues":[10,15,20],"defaultValue":15},"intervalWeeks":{"customizable":true,"allowedValues":[0,1,2],"defaultValue":1}}},
                                    "DCA":{"enabled":false,"fields":{"ticker":{"customizable":true,"allowedValues":["UPRO","QLD","BITO","EETH"],"defaultValue":"UPRO"}}}
                                  }
                                }
                                """))
                .andExpect(status().isBadRequest());

        verify(adminSettingsService, never()).updateSettings(any(), any(), anyBoolean());
    }

    @Test
    void putSettings_rejectsUnsupportedBenchmarkSymbol() throws Exception {
        mockMvc.perform(put("/api/admin/settings")
                        .with(authentication(adminToken(ADMIN_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "auth":{"approvalRequired":true},
                                  "brokers":{"MERITZ":{"enabled":false},"TOSS":{"enabled":true},"MOCK":{"enabled":true}},
                                  "strategies":{
                                    "INFINITE":{"enabled":true,"fields":{"ticker":{"customizable":true,"allowedValues":["MAGX","USD","TQQQ","SOXL"],"defaultValue":"SOXL"},"divisionCount":{"customizable":true,"allowedValues":[20,30,40],"defaultValue":20}}},
                                    "PRIVACY":{"enabled":true,"fields":{"ticker":{"customizable":false,"allowedValues":["SOXL"],"defaultValue":"SOXL"}}},
                                    "VR":{"enabled":true,"fields":{"ticker":{"customizable":false,"allowedValues":["TQQQ"],"defaultValue":"TQQQ"},"recurringMode":{"customizable":true,"allowedValues":["DEPOSIT","HOLD","WITHDRAW"],"defaultValue":"HOLD"},"bandWidth":{"customizable":true,"allowedValues":[10,15,20],"defaultValue":15},"intervalWeeks":{"customizable":true,"allowedValues":[1,2,4],"defaultValue":2}}},
                                    "DCA":{"enabled":false,"fields":{"ticker":{"customizable":true,"allowedValues":["UPRO","QLD","BITO","EETH"],"defaultValue":"UPRO"}}}
                                  },
                                  "benchmarks": {"etf": {"allowedValues": ["SPY", "TSLA"], "defaultValue": "SPY"}}
                                }
                                """))
                .andExpect(status().isBadRequest());

        verify(adminSettingsService, never()).updateSettings(any(), any(), anyBoolean());
    }

    @Test
    void updateSettings_withoutBrokerKey_returns400WithFieldPath() throws Exception {
        // 증권사 키는 모두 필요하다 — 화면은 서버 값(전체 키)을 그대로 고쳐 보낸다
        mockMvc.perform(put("/api/admin/settings")
                        .with(authentication(adminToken(ADMIN_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "auth":{"approvalRequired":false},
                                  "brokers":{"TOSS":{"enabled":false},"MOCK":{"enabled":true}},
                                  "strategies":{
                                    "INFINITE":{"enabled":true,"fields":{"ticker":{"customizable":true,"allowedValues":["MAGX","USD","TQQQ","SOXL"],"defaultValue":"SOXL"},"divisionCount":{"customizable":true,"allowedValues":[20,30,40],"defaultValue":20}}},
                                    "PRIVACY":{"enabled":true,"fields":{"ticker":{"customizable":false,"allowedValues":["SOXL"],"defaultValue":"SOXL"}}},
                                    "VR":{"enabled":true,"fields":{"ticker":{"customizable":false,"allowedValues":["TQQQ"],"defaultValue":"TQQQ"},"recurringMode":{"customizable":true,"allowedValues":["DEPOSIT","HOLD","WITHDRAW"],"defaultValue":"HOLD"},"bandWidth":{"customizable":true,"allowedValues":[10,15,20],"defaultValue":15},"intervalWeeks":{"customizable":true,"allowedValues":[1,2,4],"defaultValue":2}}},
                                    "DCA":{"enabled":false,"fields":{"ticker":{"customizable":true,"allowedValues":["UPRO","QLD","BITO","EETH"],"defaultValue":"UPRO"}}}
                                  }
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors[0].field").value("brokers[MERITZ]"));

        verify(adminSettingsService, never()).updateSettings(any(), any(), anyBoolean());
    }

    @Test
    void putSettings_fieldRejections_carryPathsForEveryBadField() throws Exception {
        // 칸별 거절을 모두 모아 경로와 함께 돌려준다 — 화면이 해당 칸에 붙인다
        mockMvc.perform(put("/api/admin/settings")
                        .with(authentication(adminToken(ADMIN_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "auth":{"approvalRequired":true},
                                  "brokers":{"MERITZ":{"enabled":false},"TOSS":{"enabled":true},"MOCK":{"enabled":true}},
                                  "strategies":{
                                    "INFINITE":{"enabled":true,"fields":{"ticker":{"customizable":true,"allowedValues":["MAGX","USD","TQQQ","SOXL"],"defaultValue":"SOXL"},"divisionCount":{"customizable":true,"allowedValues":[0,20,30],"defaultValue":20}}},
                                    "PRIVACY":{"enabled":true,"fields":{"ticker":{"customizable":false,"allowedValues":["SOXL"],"defaultValue":"SOXL"}}},
                                    "VR":{"enabled":true,"fields":{"ticker":{"customizable":false,"allowedValues":["TQQQ"],"defaultValue":"TQQQ"},"recurringMode":{"customizable":true,"allowedValues":["DEPOSIT","HOLD","WITHDRAW"],"defaultValue":"HOLD"},"bandWidth":{"customizable":true,"allowedValues":[10,15,20],"defaultValue":25},"intervalWeeks":{"customizable":true,"allowedValues":[1,2,4],"defaultValue":2}}},
                                    "DCA":{"enabled":false,"fields":{"ticker":{"customizable":true,"allowedValues":["UPRO","QLD","BITO","EETH"],"defaultValue":"UPRO"}}}
                                  }
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("입력값을 확인해 주세요."))
                .andExpect(jsonPath("$.fieldErrors.length()").value(2))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("strategies[INFINITE].fields.divisionCount"))
                .andExpect(jsonPath("$.fieldErrors[0].detail").value("허용값은 0보다 커야 합니다."))
                .andExpect(jsonPath("$.fieldErrors[1].field").value("strategies[VR].fields.bandWidth"))
                .andExpect(jsonPath("$.fieldErrors[1].detail").value("기본값은 허용 값 목록에 포함되어야 합니다."));

        verify(adminSettingsService, never()).updateSettings(any(), any(), anyBoolean());
    }

    @Test
    void putSettings_tickerOutsideCapability_pointsAtThatStrategy() throws Exception {
        // 전략이 지원하지 않는 종목이면 어느 전략의 종목 칸인지 경로로 알려준다
        mockMvc.perform(put("/api/admin/settings")
                        .with(authentication(adminToken(ADMIN_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "auth":{"approvalRequired":true},
                                  "brokers":{"MERITZ":{"enabled":false},"TOSS":{"enabled":true},"MOCK":{"enabled":true}},
                                  "strategies":{
                                    "INFINITE":{"enabled":true,"fields":{"ticker":{"customizable":true,"allowedValues":["MAGX","USD","TQQQ","SOXL"],"defaultValue":"SOXL"},"divisionCount":{"customizable":true,"allowedValues":[20,30],"defaultValue":20}}},
                                    "PRIVACY":{"enabled":true,"fields":{"ticker":{"customizable":false,"allowedValues":["SOXL"],"defaultValue":"SOXL"}}},
                                    "VR":{"enabled":true,"fields":{"ticker":{"customizable":false,"allowedValues":["TQQQ"],"defaultValue":"TQQQ"},"recurringMode":{"customizable":true,"allowedValues":["DEPOSIT","HOLD","WITHDRAW"],"defaultValue":"HOLD"},"bandWidth":{"customizable":true,"allowedValues":[10,15,20],"defaultValue":15},"intervalWeeks":{"customizable":true,"allowedValues":[1,2,4],"defaultValue":2}}},
                                    "DCA":{"enabled":false,"fields":{"ticker":{"customizable":true,"allowedValues":["UPRO","SOXL"],"defaultValue":"UPRO"}}}
                                  }
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("입력값을 확인해 주세요."))
                .andExpect(jsonPath("$.fieldErrors.length()").value(1))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("strategies[DCA].fields.ticker"));

        verify(adminSettingsService, never()).updateSettings(any(), any(), anyBoolean());
    }

    @Test
    void putSettings_benchmarkRejection_isCollectedWithStrategyRejections() throws Exception {
        // 고정 납입 모드 규칙, 밴드 폭, 벤치마크 기본값이 함께 틀리면 세 칸을 한 번에 돌려준다
        mockMvc.perform(put("/api/admin/settings")
                        .with(authentication(adminToken(ADMIN_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "auth":{"approvalRequired":true},
                                  "brokers":{"MERITZ":{"enabled":false},"TOSS":{"enabled":true},"MOCK":{"enabled":true}},
                                  "strategies":{
                                    "INFINITE":{"enabled":true,"fields":{"ticker":{"customizable":true,"allowedValues":["MAGX","USD","TQQQ","SOXL"],"defaultValue":"SOXL"},"divisionCount":{"customizable":true,"allowedValues":[20,30,40],"defaultValue":20}}},
                                    "PRIVACY":{"enabled":true,"fields":{"ticker":{"customizable":false,"allowedValues":["SOXL"],"defaultValue":"SOXL"}}},
                                    "VR":{"enabled":true,"fields":{"ticker":{"customizable":false,"allowedValues":["TQQQ"],"defaultValue":"TQQQ"},"recurringMode":{"customizable":false,"allowedValues":["DEPOSIT"],"defaultValue":"DEPOSIT"},"bandWidth":{"customizable":true,"allowedValues":[10,15,20],"defaultValue":25},"intervalWeeks":{"customizable":true,"allowedValues":[1,2,4],"defaultValue":2}}},
                                    "DCA":{"enabled":false,"fields":{"ticker":{"customizable":true,"allowedValues":["UPRO","QLD","BITO","EETH"],"defaultValue":"UPRO"}}}
                                  },
                                  "benchmarks": {"etf": {"allowedValues": ["SPY"], "defaultValue": "QQQ"}}
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("입력값을 확인해 주세요."))
                .andExpect(jsonPath("$.fieldErrors.length()").value(3))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("strategies[VR].fields.recurringMode"))
                .andExpect(jsonPath("$.fieldErrors[1].field").value("strategies[VR].fields.bandWidth"))
                .andExpect(jsonPath("$.fieldErrors[2].field").value("benchmarks.etf"))
                .andExpect(jsonPath("$.fieldErrors[2].detail").value("기본값은 허용 값 목록에 포함되어야 합니다."));

        verify(adminSettingsService, never()).updateSettings(any(), any(), anyBoolean());
    }

    @Test
    void putSettings_emptyBenchmarkValues_pointsAtBenchmarkField() throws Exception {
        // 벤치마크만 틀려도 평범한 400이 아니라 그 칸의 거절로 온다
        mockMvc.perform(put("/api/admin/settings")
                        .with(authentication(adminToken(ADMIN_ID)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "auth":{"approvalRequired":true},
                                  "brokers":{"MERITZ":{"enabled":false},"TOSS":{"enabled":true},"MOCK":{"enabled":true}},
                                  "strategies":{
                                    "INFINITE":{"enabled":true,"fields":{"ticker":{"customizable":true,"allowedValues":["MAGX","USD","TQQQ","SOXL"],"defaultValue":"SOXL"},"divisionCount":{"customizable":true,"allowedValues":[20,30,40],"defaultValue":20}}},
                                    "PRIVACY":{"enabled":true,"fields":{"ticker":{"customizable":false,"allowedValues":["SOXL"],"defaultValue":"SOXL"}}},
                                    "VR":{"enabled":true,"fields":{"ticker":{"customizable":false,"allowedValues":["TQQQ"],"defaultValue":"TQQQ"},"recurringMode":{"customizable":false,"allowedValues":["HOLD"],"defaultValue":"HOLD"},"bandWidth":{"customizable":true,"allowedValues":[10,15,20],"defaultValue":15},"intervalWeeks":{"customizable":true,"allowedValues":[1,2,4],"defaultValue":2}}},
                                    "DCA":{"enabled":false,"fields":{"ticker":{"customizable":true,"allowedValues":["UPRO","QLD","BITO","EETH"],"defaultValue":"UPRO"}}}
                                  },
                                  "benchmarks": {"etf": {"allowedValues": [], "defaultValue": "SPY"}}
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fieldErrors.length()").value(1))
                .andExpect(jsonPath("$.fieldErrors[0].field").value("benchmarks.etf"));

        verify(adminSettingsService, never()).updateSettings(any(), any(), anyBoolean());
    }
}
