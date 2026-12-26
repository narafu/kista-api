package com.kista.tradingcore.stats.adapter.in.web;

import com.kista.tradingcore.stats.domain.backtest.BacktestCommand;
import com.kista.tradingcore.stats.domain.backtest.BacktestPoint;
import com.kista.tradingcore.stats.domain.backtest.BacktestResult;
import com.kista.tradingcore.stats.domain.backtest.BacktestSummary;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.stats.application.service.BacktestService;
import com.kista.tradingcore.stats.application.service.DcaBacktestService;
import com.kista.tradingcore.stats.domain.backtest.DcaBacktestCommand;
import com.kista.tradingcore.stats.domain.backtest.DcaBacktestStats;
import com.kista.tradingcore.stats.domain.backtest.DcaCashFlowMode;
import com.kista.shared.kernel.DcaSkipReason;
import com.kista.shared.platform.PlatformJsonConfig;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.kernel.StrategyTicker;

@WebMvcTest(BacktestController.class)
@Import(PlatformJsonConfig.class)
@Execution(ExecutionMode.SAME_THREAD)
class BacktestControllerTest {

    @Autowired MockMvc mockMvc;
    @MockitoBean BacktestService backtestService;
    @MockitoBean DcaBacktestService dcaBacktestService;

    private static final UUID USER_ID = UUID.randomUUID();

    private static UsernamePasswordAuthenticationToken auth() {
        return new UsernamePasswordAuthenticationToken(USER_ID, null, List.of());
    }

    private static BacktestResult result() {
        return new BacktestResult(
                List.of(new BacktestPoint(LocalDate.of(2024, 1, 2), new BigDecimal("1000.00"), new BigDecimal("1000.00")),
                        new BacktestPoint(LocalDate.of(2024, 1, 3), new BigDecimal("1100.00"), new BigDecimal("1000.00"))),
                new BacktestSummary(new BigDecimal("1100.00"), new BigDecimal("1000.00"),
                        new BigDecimal("0.1000000000"), new BigDecimal("2.5000000000"),
                        new BigDecimal("-0.0500000000"), 3, 2),
                List.of(LocalDate.of(2024, 1, 3)),
                List.of("체결은 일봉 고가/저가 터치 기준으로 판정됩니다"));
    }

    @Test
    void 백테스트_결과를_반환한다() throws Exception {
        when(backtestService.run(any())).thenReturn(result());

        mockMvc.perform(get("/api/backtest")
                        .param("type", "VR").param("ticker", "TQQQ")
                        .param("from", "2024-01-01").param("to", "2024-01-05")
                        .param("seed", "1000")
                        .param("vrBandWidth", "15").param("vrIntervalWeeks", "4")
                        .param("vrRecurringAmount", "100").param("vrInitialValue", "500")
                        .with(authentication(auth())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.points.length()").value(2))
                .andExpect(jsonPath("$.points[1].date").value("2024-01-03"))
                .andExpect(jsonPath("$.points[1].totalAsset").value(1100.00))
                .andExpect(jsonPath("$.summary.finalAsset").value(1100.00))
                .andExpect(jsonPath("$.summary.totalReturnRate").value(0.1))
                .andExpect(jsonPath("$.summary.tradeCount").value(3))
                .andExpect(jsonPath("$.summary.cycleCount").value(2))
                .andExpect(jsonPath("$.cycleStartDates[0]").value("2024-01-03"))
                .andExpect(jsonPath("$.warnings.length()").value(1));

        ArgumentCaptor<BacktestCommand> captor = ArgumentCaptor.forClass(BacktestCommand.class);
        verify(backtestService).run(captor.capture());
        BacktestCommand command = captor.getValue();
        assertThat(command.type()).isEqualTo(StrategyType.VR);
        assertThat(command.ticker()).isEqualTo(StrategyTicker.TQQQ);
        assertThat(command.from()).isEqualTo(LocalDate.of(2024, 1, 1));
        assertThat(command.to()).isEqualTo(LocalDate.of(2024, 1, 5));
        assertThat(command.seed()).isEqualByComparingTo("1000");
        assertThat(command.vrRecurringAmount()).isEqualTo(100);
        assertThat(command.vrInitialValue()).isEqualByComparingTo("500");
        assertThat(command.divisionCount()).isNull();
    }

    @Test
    void seed와_vrRecurringAmount는_생략하면_커맨드가_0으로_정한다() throws Exception {
        when(backtestService.run(any())).thenReturn(result());

        mockMvc.perform(get("/api/backtest")
                        .param("type", "INFINITE").param("ticker", "TQQQ")
                        .param("from", "2024-01-01").param("to", "2024-01-05")
                        .param("initialHoldings", "10").param("initialAvgPrice", "50")
                        .with(authentication(auth())))
                .andExpect(status().isOk());

        ArgumentCaptor<BacktestCommand> captor = ArgumentCaptor.forClass(BacktestCommand.class);
        verify(backtestService).run(captor.capture());
        assertThat(captor.getValue().seed()).isEqualByComparingTo("0");
        assertThat(captor.getValue().vrRecurringAmount()).isZero();
    }

    @Test
    void 필수_파라미터가_없으면_400이다() throws Exception {
        mockMvc.perform(get("/api/backtest")
                        .param("ticker", "TQQQ")
                        .param("from", "2024-01-01").param("to", "2024-01-05")
                        .param("seed", "1000")
                        .with(authentication(auth())))
                .andExpect(status().isBadRequest())
                // @ParameterObject + @Valid — 누락 칸은 fieldErrors로 준다(칸 이름 = 쿼리 이름)
                .andExpect(jsonPath("$.fieldErrors[0].field").value("type"))
                .andExpect(jsonPath("$.fieldErrors[0].detail").value("전략 종류는 필수입니다."));

        verifyNoInteractions(backtestService);
    }

    // --- DCA 전용 요청 ---

    private static final String DCA_BODY = """
            {"ticker":"UPRO","from":"2025-03-03","to":"2025-03-07","seed":0,
             "rules":[{"direction":"BUY","frequency":"WEEKLY","dayOfWeek":"MONDAY","orderType":"MOC",
                       "sizing":{"type":"AMOUNT","amount":200},"shortfall":"PARTIAL",
                       "conditions":[{"indicator":"RSI","operator":"LT","threshold":30}]}]}
            """;

    private static BacktestResult dcaResult() {
        BacktestResult base = result();
        DcaBacktestStats dca = new DcaBacktestStats(DcaCashFlowMode.DEPOSIT_PER_ROUND, new BigDecimal("0.0500000000"),
                new BigDecimal("1000"), new BigDecimal("50.00"), new BigDecimal("950.00"), 19, new BigDecimal("50.00"), 5, 4, 4, 0,
                List.of(new DcaBacktestStats.SkipCount(DcaSkipReason.CONDITION_NOT_MET, 1)),
                List.of(new DcaBacktestStats.RuleStats(1, 4, 4, 1)));
        return new BacktestResult(base.points(), base.summary(), List.of(), base.warnings(), dca);
    }

    @Test
    void DCA_백테스트는_규칙_본문을_커맨드로_바꿔_DCA_집계를_싣는다() throws Exception {
        when(dcaBacktestService.run(any())).thenReturn(dcaResult());

        mockMvc.perform(post("/api/backtest/dca").contentType(MediaType.APPLICATION_JSON).content(DCA_BODY)
                        .with(authentication(auth())).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dca.cashFlowMode").value("DEPOSIT_PER_ROUND"))
                .andExpect(jsonPath("$.dca.totalDeposited").value(1000))
                .andExpect(jsonPath("$.dca.endingCash").value(50.00))
                .andExpect(jsonPath("$.dca.skips[0].reason").value("CONDITION_NOT_MET"))
                .andExpect(jsonPath("$.dca.rules[0].ruleNumber").value(1));

        ArgumentCaptor<DcaBacktestCommand> captor = ArgumentCaptor.forClass(DcaBacktestCommand.class);
        verify(dcaBacktestService).run(captor.capture());
        DcaBacktestCommand command = captor.getValue();
        assertThat(command.ticker()).isEqualTo(StrategyTicker.UPRO);
        assertThat(command.cashFlowMode()).isNull(); // 기본값은 서비스가 정한다
        assertThat(command.config().rules()).singleElement().satisfies(r -> assertThat(r.ruleKey()).isEqualTo("rule-1"));
        verifyNoInteractions(backtestService);
    }

    @Test
    void DCA_백테스트_규칙이_없으면_400() throws Exception {
        mockMvc.perform(post("/api/backtest/dca").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ticker\":\"UPRO\",\"from\":\"2025-03-03\",\"to\":\"2025-03-07\"}")
                        .with(authentication(auth())).with(csrf()))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.detail").value("DCA 규칙은 필수입니다."));

        verifyNoInteractions(dcaBacktestService);
    }

    @Test
    void 기존_전략_응답의_dca는_null이다() throws Exception {
        when(backtestService.run(any())).thenReturn(result());

        mockMvc.perform(get("/api/backtest")
                        .param("type", "INFINITE").param("ticker", "TQQQ")
                        .param("from", "2024-01-01").param("to", "2024-01-05").param("seed", "1000")
                        .with(authentication(auth())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dca").doesNotExist());
    }

    @Test
    void DCA_데이터_범위는_공포탐욕_최소_시작일을_준다() throws Exception {
        when(dcaBacktestService.fearGreedStartDate()).thenReturn(LocalDate.of(2021, 1, 23));

        mockMvc.perform(get("/api/backtest/dca/coverage").with(authentication(auth())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fearGreedFrom").value("2021-01-23"));
    }

    // 쿼리 숫자는 JSON 매퍼를 거치지 않는다 — 같은 범위 제한이 변환기로도 걸려야 한다
    @Test
    void 쿼리의_지나치게_큰_지수는_400이다() throws Exception {
        mockMvc.perform(get("/api/backtest")
                        .param("type", "INFINITE").param("ticker", "SOXL")
                        .param("from", "2024-01-01").param("to", "2024-01-05")
                        .param("seed", "1e1000000")
                        .with(authentication(auth())))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(backtestService);
    }

    @Test
    void 본문의_지나치게_큰_지수는_400이다() throws Exception {
        mockMvc.perform(post("/api/backtest/dca")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(DCA_BODY.replace("\"seed\":0", "\"seed\":1e1000000"))
                        .with(authentication(auth())).with(csrf()))
                .andExpect(status().isBadRequest());

        verifyNoInteractions(dcaBacktestService);
    }
}
