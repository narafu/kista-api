package com.kista.tradingcore.broker.adapter.out.meritz;

import com.kista.shared.kernel.Broker;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.broker.adapter.out.internal.CallIntervalGate;
import com.kista.tradingcore.broker.domain.model.BrokerAccountRef;
import com.kista.tradingcore.broker.domain.model.meritz.MeritzApiException;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

@ExtendWith(MockitoExtension.class)
class MeritzPriceApiTest {

    private static final String BASE = "https://meritz.test";
    private static final BrokerAccountRef ACCOUNT =
            new BrokerAccountRef(UUID.randomUUID(), "app-key", "secret", null, null, Broker.MERITZ);
    private static final String PRICE = "{\"rsp_cd\":\"0000\",\"data\":{\"prpr\":\"82.1100\",\"prdy_clpr\":\"103.2400\"}}";

    @Mock MeritzAuthApi authApi;

    private MockRestServiceServer server;
    private MeritzPriceApi api;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
        server = MockRestServiceServer.bindTo(builder).build();
        when(authApi.getToken(ACCOUNT)).thenReturn("tok");
        MeritzHttpClient http = new MeritzHttpClient(builder.build(), authApi, JsonMapper.builder().build(),
                new CallIntervalGate(0, 20_000), 1, new SimpleMeterRegistry());
        api = new MeritzPriceApi(http, new MeritzExchangeRegistry());
    }

    private void expectPrice(String body) {
        server.expect(requestTo(org.hamcrest.Matchers.startsWith(BASE + "/market/v1/overseas/prices")))
                .andExpect(queryParam("mrkt_div_code", "OV"))
                .andExpect(queryParam("mrkt_cls_code", "AX"))
                .andExpect(queryParam("iscd", "SOXL"))
                .andExpect(queryParam("dely_rltm_cls_code", "0"))
                .andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON).body(body));
    }

    @Test
    void price_reads_prpr() {
        expectPrice(PRICE);

        BigDecimal price = api.getPrice(StrategyTicker.SOXL, ACCOUNT);

        assertThat(price).isEqualByComparingTo("82.1100");
        server.verify();
    }

    @Test
    void zero_price_throws() {
        expectPrice("{\"rsp_cd\":\"0000\",\"data\":{\"prpr\":\"0.0000\",\"prdy_clpr\":\"103.2400\"}}");

        assertThatThrownBy(() -> api.getPrice(StrategyTicker.SOXL, ACCOUNT)).isInstanceOf(MeritzApiException.class);
    }

    @Test
    void currentPrices_calls_price_per_ticker() {
        expectPrice(PRICE);

        Map<StrategyTicker, BigDecimal> prices = api.currentPrices(ACCOUNT, List.of(StrategyTicker.SOXL));

        assertThat(prices.get(StrategyTicker.SOXL)).isEqualByComparingTo("82.1100");
        server.verify();
    }

    // 한 종목 실패는 그 종목 키만 빠진다 — 같은 계좌의 다른 종목 전략까지 빠지지 않게(토스와 같은 계약)
    @Test
    void currentPrices_oneTickerFails_dropsOnlyThatKey() {
        expectPrice(PRICE);
        server.expect(requestTo(org.hamcrest.Matchers.startsWith(BASE + "/market/v1/overseas/prices")))
                .andExpect(queryParam("iscd", "TQQQ"))
                .andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"rsp_cd\":\"0000\",\"data\":{\"prpr\":\"0\"}}"));

        Map<StrategyTicker, BigDecimal> prices = api.currentPrices(ACCOUNT, List.of(StrategyTicker.SOXL, StrategyTicker.TQQQ));

        assertThat(prices).containsOnlyKeys(StrategyTicker.SOXL);
        assertThat(prices.get(StrategyTicker.SOXL)).isEqualByComparingTo("82.1100");
        server.verify();
    }

    // 모든 종목이 실패하면 예외 — 단건 호출부(투자금 주식 추가의 BrokerCallGuard.wrap)가 원인 타입을 그대로 받는다
    @Test
    void currentPrices_allTickersFail_throws() {
        expectPrice("{\"rsp_cd\":\"0000\",\"data\":{\"prpr\":\"0.0000\"}}");

        assertThatThrownBy(() -> api.currentPrices(ACCOUNT, List.of(StrategyTicker.SOXL)))
                .isInstanceOf(MeritzApiException.class);
    }
}
