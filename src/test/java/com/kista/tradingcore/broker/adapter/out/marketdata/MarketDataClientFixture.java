package com.kista.tradingcore.broker.adapter.out.marketdata;

import com.kista.shared.platform.alpaca.AlpacaProperties;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.Clock;

import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

// 다른 패키지 테스트가 실제 캐시·보정 로직을 가진 MarketDataClient를 쓰게 한다(생성자가 package-private)
public final class MarketDataClientFixture {

    private MarketDataClientFixture() {}

    // 일봉 조회에 항상 barsJson으로 답한다. null이면 500
    public static MarketDataClient answeringBars(String barsJson, Clock clock) {
        RestClient.Builder builder = RestClient.builder().baseUrl("https://data.test");
        MockRestServiceServer.bindTo(builder).build()
                .expect(ExpectedCount.manyTimes(), requestTo(startsWith("https://data.test/v2/stocks/bars")))
                .andRespond(barsJson != null ? withSuccess(barsJson, MediaType.APPLICATION_JSON) : withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
        return new MarketDataClient(builder.build(), new AlpacaProperties(null, "test-key", "test-secret", "https://data.test"), clock);
    }
}
