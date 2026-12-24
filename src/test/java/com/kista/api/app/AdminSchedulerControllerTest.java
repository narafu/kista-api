package com.kista.api.app;

import com.kista.shared.support.FixedClockTestConfig;
import com.kista.api.benchmark.adapter.in.schedule.KbLandHousingBenchmarkScheduler;
import com.kista.api.benchmark.adapter.in.schedule.KbLandPriceIndexScheduler;
import com.kista.api.benchmark.adapter.in.schedule.MarketIndexPriceSyncScheduler;
import com.kista.tradingcore.trading.adapter.in.schedule.TradingBatchScheduler;
import com.kista.tradingcore.trading.domain.model.ManualRunCheck;
import com.kista.tradingcore.trading.domain.model.ManualRunCheck.RejectReason;
import com.kista.tradingcore.trading.domain.model.TradingBatchStep.Window;
import com.kista.shared.platform.security.InternalTokenAuthFilter;
import com.kista.shared.platform.security.JwtAuthFilter;
import com.kista.shared.platform.security.SecurityConfig;
import com.kista.shared.platform.security.TokenBlacklistPort;
import com.kista.api.ops.adapter.out.persistence.audit.AppErrorLogStore;
import com.kista.api.ops.domain.model.AuditAction;
import com.kista.api.ops.application.event.AdminActionPerformedEvent;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import org.springframework.test.json.JsonCompareMode;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

import static com.kista.shared.support.WebMvcTestSupport.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.after;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

// 스케쥴러 빈이 정상 등록된 상태(kista-scheduler role)에서의 수동 트리거 API 검증
// 벤치마크 3종 + trading 개장/마감 수동 트리거
@WebMvcTest(controllers = AdminSchedulerController.class, properties = "kista.role=all") // worker 전용 컨트롤러 — 슬라이스는 test 프로필이 없어 기본값(web)이면 빈이 없다
@Import({SecurityConfig.class, RootSecurityPolicy.class, JwtAuthFilter.class, FixedClockTestConfig.class, InternalTokenAuthFilter.class})
@Execution(ExecutionMode.SAME_THREAD)
@RecordApplicationEvents
class AdminSchedulerControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean AppErrorLogStore appErrorLogStore;
    @MockitoBean
    private JwtDecoder jwtDecoder; // JwtDecoderConfig의 실제 빈 생성 방지 + JwtAuthFilter 의존성 주입용
    @MockitoBean TokenBlacklistPort tokenBlacklistPort; // JwtAuthFilter 블랙리스트 체크 의존성

    @MockitoBean private KbLandHousingBenchmarkScheduler kbLandScheduler;
    @MockitoBean private KbLandPriceIndexScheduler kbLandPriceIndexScheduler;
    @MockitoBean private MarketIndexPriceSyncScheduler marketIndexPriceSyncScheduler;
    @MockitoBean private TradingBatchScheduler tradingBatchScheduler;
    @Autowired ApplicationEvents events; // 감사 이벤트 발행 확인

    private static final java.util.UUID ADMIN_UUID = DEV_ADMIN_UUID;
    private static final java.util.UUID USER_UUID = DEV_USER_UUID;

    @Test
    void triggerKbLandHousingBenchmark_adminToken_returns202AndRunsScheduler() throws Exception {
        mockMvc.perform(post("/api/admin/scheduler/kbland-housing-benchmark")
                        .with(csrf())
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isAccepted());

        verify(kbLandScheduler, timeout(2000)).runNow();
        verifyAudited("kbland-housing-benchmark");
    }

    @Test
    void triggerKbLandPriceIndex_adminToken_returns202AndRunsScheduler() throws Exception {
        mockMvc.perform(post("/api/admin/scheduler/kbland-price-index")
                        .with(csrf())
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isAccepted());

        verify(kbLandPriceIndexScheduler, timeout(2000)).runNow();
        verifyAudited("kbland-price-index");
    }

    @Test
    void triggerMarketIndexPriceSync_adminToken_returns202AndRunsScheduler() throws Exception {
        mockMvc.perform(post("/api/admin/scheduler/market-index-prices")
                        .with(csrf())
                        .with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isAccepted());

        verify(marketIndexPriceSyncScheduler, timeout(2000)).runNow();
        verifyAudited("market-index-prices");
    }

    private static final Window WINDOW = new Window(Instant.parse("2027-01-25T19:30:00Z"), Instant.parse("2027-01-25T20:50:00Z"));
    private static final LocalDate TRADE_DATE = LocalDate.of(2027, 1, 26);

    @Test
    void triggerOpen_accepted_returns202AndRunsScheduler() throws Exception {
        when(tradingBatchScheduler.checkOpenNow()).thenReturn(new ManualRunCheck(null, TRADE_DATE, WINDOW));

        mockMvc.perform(post("/api/admin/scheduler/open").with(csrf()).with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isAccepted())
                .andExpect(content().json("""
                        {"accepted":true,"reasonCode":null,"tradeDate":"2027-01-26",
                         "windowStart":"2027-01-26T04:30:00+09:00","windowEnd":"2027-01-26T05:50:00+09:00"}""", JsonCompareMode.STRICT));

        verify(tradingBatchScheduler, timeout(2000)).runOpenNow();
        verifyAudited("open");
    }

    @Test
    void triggerClose_accepted_returns202AndRunsScheduler() throws Exception {
        when(tradingBatchScheduler.checkCloseNow()).thenReturn(new ManualRunCheck(null, TRADE_DATE, WINDOW));

        mockMvc.perform(post("/api/admin/scheduler/close").with(csrf()).with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.accepted").value(true));

        verify(tradingBatchScheduler, timeout(2000)).runCloseNow();
        verifyAudited("close");
    }

    // 거절은 오류가 아니라 200이고, 실행하지 않되 누가 눌렀는지와 사유를 감사 로그에 남긴다
    @Test
    void triggerOpen_rejected_returns200WithReasonWithoutRunning() throws Exception {
        when(tradingBatchScheduler.checkOpenNow()).thenReturn(new ManualRunCheck(RejectReason.HOLIDAY, TRADE_DATE, null));

        mockMvc.perform(post("/api/admin/scheduler/open").with(csrf()).with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {"accepted":false,"reasonCode":"HOLIDAY","tradeDate":"2027-01-26","windowStart":null,"windowEnd":null}""", JsonCompareMode.STRICT));

        verify(tradingBatchScheduler, after(200).never()).runOpenNow();
        verifyAudited(Map.of("job", "open", "reasonCode", "HOLIDAY"));
    }

    @Test
    void triggerClose_rejected_returns200WithWindow() throws Exception {
        when(tradingBatchScheduler.checkCloseNow()).thenReturn(new ManualRunCheck(RejectReason.OUTSIDE_WINDOW, TRADE_DATE, WINDOW));

        mockMvc.perform(post("/api/admin/scheduler/close").with(csrf()).with(authentication(adminToken(ADMIN_UUID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reasonCode").value("OUTSIDE_WINDOW"))
                .andExpect(jsonPath("$.windowStart").value("2027-01-26T04:30:00+09:00"));

        verify(tradingBatchScheduler, after(200).never()).runCloseNow();
        verifyAudited(Map.of("job", "close", "reasonCode", "OUTSIDE_WINDOW"));
    }

    // 접수 시점에 누가 어떤 트리거를 눌렀는지 감사 로그에 남긴다
    private void verifyAudited(String job) {
        verifyAudited(Map.of("job", job));
    }

    private void verifyAudited(Map<String, Object> payload) {
        assertThat(events.stream(AdminActionPerformedEvent.class)).containsExactly(
                new AdminActionPerformedEvent(ADMIN_UUID, AuditAction.SCHEDULER_TRIGGER, null, payload));
    }
}
