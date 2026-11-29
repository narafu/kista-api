package com.kista.api.web;

import com.kista.api.benchmark.adapter.in.schedule.KbLandHousingBenchmarkScheduler;
import com.kista.api.benchmark.adapter.in.schedule.KbLandPriceIndexScheduler;
import com.kista.api.benchmark.adapter.in.schedule.MarketIndexPriceSyncScheduler;
import com.kista.tradingcore.trading.adapter.in.schedule.TradingCloseScheduler;
import com.kista.tradingcore.trading.adapter.in.schedule.TradingOpenScheduler;
import com.kista.shared.platform.security.InternalTokenAuthFilter;
import com.kista.shared.platform.security.JwtAuthFilter;
import com.kista.shared.platform.security.SecurityConfig;
import com.kista.shared.platform.security.TokenBlacklistPort;
import com.kista.api.admin.application.port.output.AppErrorLogPort;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import static com.kista.shared.support.WebMvcTestSupport.*;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 스케쥴러 빈이 정상 등록된 상태(kista-scheduler role)에서의 수동 트리거 API 검증
// 벤치마크 3종 + trading 개장/마감 수동 트리거
@WebMvcTest(controllers = AdminSchedulerController.class, properties = "kista.role=all") // worker 전용 컨트롤러 — 슬라이스는 test 프로필이 없어 기본값(web)이면 빈이 없다
@Import({SecurityConfig.class, RootSecurityPolicy.class, JwtAuthFilter.class, InternalTokenAuthFilter.class})
@Execution(ExecutionMode.SAME_THREAD)
class AdminSchedulerControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean AppErrorLogPort appErrorLogPort;
    @MockitoBean
    private JwtDecoder jwtDecoder; // JwtDecoderConfig의 실제 빈 생성 방지 + JwtAuthFilter 의존성 주입용
    @MockitoBean TokenBlacklistPort tokenBlacklistPort; // JwtAuthFilter 블랙리스트 체크 의존성

    @MockitoBean private KbLandHousingBenchmarkScheduler kbLandScheduler;
    @MockitoBean private KbLandPriceIndexScheduler kbLandPriceIndexScheduler;
    @MockitoBean private MarketIndexPriceSyncScheduler marketIndexPriceSyncScheduler;
    @MockitoBean private TradingOpenScheduler openScheduler;
    @MockitoBean private TradingCloseScheduler closeScheduler;

    private static final java.util.UUID ADMIN_UUID = DEV_ADMIN_UUID;
    private static final java.util.UUID USER_UUID = DEV_USER_UUID;

    @Test
    void triggerKbLandHousingBenchmark_adminToken_returns202AndRunsScheduler() throws Exception {
        mockMvc.perform(post("/api/admin/scheduler/kbland-housing-benchmark")
                        .with(csrf())
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isAccepted());

        verify(kbLandScheduler, timeout(2000)).runNow();
    }

    @Test
    void triggerKbLandPriceIndex_adminToken_returns202AndRunsScheduler() throws Exception {
        mockMvc.perform(post("/api/admin/scheduler/kbland-price-index")
                        .with(csrf())
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isAccepted());

        verify(kbLandPriceIndexScheduler, timeout(2000)).runNow();
    }

    @Test
    void triggerKbLandPriceIndexFullRefresh_adminToken_returns202AndRunsScheduler() throws Exception {
        mockMvc.perform(post("/api/admin/scheduler/kbland-price-index/full-refresh")
                        .with(csrf())
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isAccepted());

        verify(kbLandPriceIndexScheduler, timeout(2000)).runFullRefreshNow();
    }

    @Test
    void triggerMarketIndexPriceSync_adminToken_returns202AndRunsScheduler() throws Exception {
        mockMvc.perform(post("/api/admin/scheduler/market-index-prices")
                        .with(csrf())
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isAccepted());

        verify(marketIndexPriceSyncScheduler, timeout(2000)).runNow();
    }

    @Test
    void triggerKbLandHousingBenchmark_userToken_returns403() throws Exception {
        mockMvc.perform(post("/api/admin/scheduler/kbland-housing-benchmark")
                        .with(csrf())
                        .with(authentication(userTokenWithRole(USER_UUID))))
                .andExpect(status().isForbidden());
    }

    @Test
    void triggerOpen_adminToken_returns202AndRunsScheduler() throws Exception {
        mockMvc.perform(post("/api/admin/scheduler/open")
                        .with(csrf())
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isAccepted());

        verify(openScheduler, timeout(2000)).runNow();
    }

    @Test
    void triggerClose_adminToken_returns202AndRunsScheduler() throws Exception {
        mockMvc.perform(post("/api/admin/scheduler/close")
                        .with(csrf())
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isAccepted());

        verify(closeScheduler, timeout(2000)).runNow();
    }

    @Test
    void triggerOpen_userToken_returns403() throws Exception {
        mockMvc.perform(post("/api/admin/scheduler/open")
                        .with(csrf())
                        .with(authentication(userTokenWithRole(USER_UUID))))
                .andExpect(status().isForbidden());
    }
}
