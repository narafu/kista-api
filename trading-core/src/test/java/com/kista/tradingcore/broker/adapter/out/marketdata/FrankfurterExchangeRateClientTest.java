package com.kista.tradingcore.broker.adapter.out.marketdata;

import com.kista.shared.support.FixedClockTestConfig;
import com.kista.tradingcore.broker.domain.model.ReferenceExchangeRate;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.ExpectedCount;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

// 응답 JSON은 Frankfurter 실호출(2026-11-29)의 형태다
class FrankfurterExchangeRateClientTest {

    private static final String LATEST = "https://fx.test/v1/latest?base=USD&symbols=KRW";
    private static final String BODY = """
            {"amount":1.0,"base":"USD","date":"2026-11-27","rates":{"KRW":1334.9}}
            """;

    private final RestClient.Builder builder = RestClient.builder().baseUrl("https://fx.test/v1");
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final FrankfurterExchangeRateClient client =
            new FrankfurterExchangeRateClient(builder.build(), FixedClockTestConfig.FIXED);

    @Test
    @DisplayName("정상 응답을 파싱하고 두 번째 호출은 HTTP 없이 캐시에서 준다")
    void usdKrw_parsesAndCaches() {
        server.expect(ExpectedCount.once(), requestTo(LATEST)).andRespond(withSuccess(BODY, MediaType.APPLICATION_JSON));

        ReferenceExchangeRate first = client.usdKrw();
        ReferenceExchangeRate second = client.usdKrw();

        assertThat(first.rate()).isEqualByComparingTo("1334.9");
        assertThat(first.rateDate()).isEqualTo(LocalDate.of(2026, 11, 27));
        assertThat(first.source()).isEqualTo("FRANKFURTER");
        assertThat(second).isEqualTo(first);
        server.verify();
    }

    @Test
    @DisplayName("HTTP 실패와 0 이하·누락 환율은 예외이고 캐시되지 않아 다음 호출이 재조회한다")
    void usdKrw_failureNotCached() {
        server.expect(ExpectedCount.once(), requestTo(LATEST)).andRespond(withStatus(HttpStatus.BAD_GATEWAY));
        server.expect(ExpectedCount.once(), requestTo(LATEST))
                .andRespond(withSuccess("{\"date\":\"2026-11-27\",\"rates\":{\"KRW\":0}}", MediaType.APPLICATION_JSON));
        server.expect(ExpectedCount.once(), requestTo(LATEST))
                .andRespond(withSuccess("{\"date\":\"2026-11-27\",\"rates\":{}}", MediaType.APPLICATION_JSON));
        server.expect(ExpectedCount.once(), requestTo(LATEST))
                .andRespond(withSuccess("{\"rates\":{\"KRW\":1334.9}}", MediaType.APPLICATION_JSON));
        server.expect(ExpectedCount.once(), requestTo(LATEST)).andRespond(withSuccess(BODY, MediaType.APPLICATION_JSON));

        assertThatThrownBy(client::usdKrw).isInstanceOf(RuntimeException.class);
        assertThatThrownBy(client::usdKrw).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(client::usdKrw).isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(client::usdKrw).isInstanceOf(IllegalStateException.class); // 기준일 누락
        assertThat(client.usdKrw().rate()).isEqualByComparingTo("1334.9");
        server.verify();
    }
}
