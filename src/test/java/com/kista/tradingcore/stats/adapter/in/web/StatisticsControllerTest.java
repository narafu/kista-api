package com.kista.tradingcore.stats.adapter.in.web;

import com.kista.tradingcore.support.StubBrokerApiException;
import com.kista.tradingcore.broker.domain.model.DailyTransaction;
import com.kista.tradingcore.broker.domain.model.DailyTransactionResult;
import com.kista.shared.kernel.Currency;
import com.kista.shared.kernel.OrderDirection;
import com.kista.tradingcore.broker.domain.model.PresentBalanceResult;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.stats.application.service.AccountStatisticsService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.kista.shared.support.WebMvcTestSupport.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(StatisticsController.class)
@Execution(ExecutionMode.SAME_THREAD)
class StatisticsControllerTest {

    @Autowired MockMvc mockMvc;
    @MockitoBean AccountStatisticsService accountStatistics;

    private static final UUID ACCOUNT_ID = UUID.fromString("00000000-0000-0000-0000-000000000099");

    @Test
    void portfolio_returns_200_with_result() throws Exception {
        PresentBalanceResult result = new PresentBalanceResult(
                List.of(new PresentBalanceResult.Item(StrategyTicker.SOXL, 3, new BigDecimal("25.50"))),
                new BigDecimal("7926.03"), new BigDecimal("120000"));
        when(accountStatistics.getPresentBalance(eq(ACCOUNT_ID), any()))
                .thenReturn(result);

        mockMvc.perform(get("/api/accounts/" + ACCOUNT_ID + "/portfolio")
                        .with(authentication(userToken(DEV_USER_UUID))))
                .andExpect(status().isOk())
                // 예수금은 통화별로 따로 내리고, 쓰지 않는 USD 총자산 칸은 없다
                .andExpect(jsonPath("$.summary.deposit").value(7926.03))
                .andExpect(jsonPath("$.summary.depositKrw").value(120000))
                .andExpect(jsonPath("$.summary.posEvalUsd").value(76.50))
                // 화면이 읽는 세 값만 내린다
                .andExpect(jsonPath("$.summary.length()").value(3))
                .andExpect(jsonPath("$.positions").doesNotExist());
    }

    @Test
    void portfolio_returns_deposits_and_null_evaluation_when_price_missing() throws Exception {
        PresentBalanceResult result = new PresentBalanceResult(
                List.of(new PresentBalanceResult.Item(StrategyTicker.SOXL, 3, null)),
                new BigDecimal("7926.03"), new BigDecimal("120000"));
        when(accountStatistics.getPresentBalance(eq(ACCOUNT_ID), any())).thenReturn(result);

        mockMvc.perform(get("/api/accounts/" + ACCOUNT_ID + "/portfolio")
                        .with(authentication(userToken(DEV_USER_UUID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.summary.deposit").value(7926.03))
                .andExpect(jsonPath("$.summary.depositKrw").value(120000))
                // 평가금은 키를 두고 null로 내린다(0이나 일부 합이 아니다)
                .andExpect(jsonPath("$.summary.posEvalUsd").value((Object) null));
    }

    @Test
    void prices_returns_200_with_ticker_price_list() throws Exception {
        Map<StrategyTicker, BigDecimal> priceMap = new LinkedHashMap<>();
        priceMap.put(StrategyTicker.TQQQ, new BigDecimal("120.50"));
        priceMap.put(StrategyTicker.SOXL, new BigDecimal("35.20"));
        when(accountStatistics.getPrices(eq(ACCOUNT_ID), any(), any()))
                .thenReturn(priceMap);

        mockMvc.perform(get("/api/accounts/" + ACCOUNT_ID + "/prices")
                        .param("tickers", "TQQQ", "SOXL")
                        .with(authentication(userToken(DEV_USER_UUID))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.prices[0].ticker").value("TQQQ"))
                .andExpect(jsonPath("$.prices[0].price").value(120.50))
                .andExpect(jsonPath("$.prices[1].ticker").value("SOXL"))
                .andExpect(jsonPath("$.prices[1].price").value(35.20));
    }

    @Test
    void prices_returns_400_when_tickers_empty() throws Exception {
        mockMvc.perform(get("/api/accounts/" + ACCOUNT_ID + "/prices")
                        .with(authentication(userToken(DEV_USER_UUID))))
                .andExpect(status().isBadRequest());
    }

    @Test
    void prices_returns_503_on_broker_error() throws Exception {
        when(accountStatistics.getPrices(any(), any(), any()))
                .thenThrow(new StubBrokerApiException("Toss API 오류"));

        mockMvc.perform(get("/api/accounts/" + ACCOUNT_ID + "/prices")
                        .param("tickers", "TQQQ")
                        .with(authentication(userToken(DEV_USER_UUID))))
                .andExpect(status().isServiceUnavailable());
    }
}
