package com.kista.api.market.adapter.out.feargreed;

import com.kista.api.market.domain.model.FearGreedRating;
import com.kista.shared.platform.http.CnnRestClients;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class CnnFearGreedAdapterTest {

    private static final String URL = "https://production.dataviz.cnn.io/index/fearandgreed/graphdata";

    private MockRestServiceServer server;

    private CnnFearGreedAdapter adapterRespondingWith(String json) {
        RestClient.Builder builder = RestClient.builder().requestInterceptor(CnnRestClients.browserHeaderInterceptor());
        server = MockRestServiceServer.bindTo(builder).build();
        server.expect(requestTo(URL)).andRespond(withSuccess(json, MediaType.APPLICATION_JSON));
        return new CnnFearGreedAdapter(builder.build());
    }

    @Test
    void fetch_parses_plain_json_response_without_accept_encoding_header() {
        RestClient.Builder builder = RestClient.builder().requestInterceptor(CnnRestClients.browserHeaderInterceptor());
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        CnnFearGreedAdapter adapter = new CnnFearGreedAdapter(builder.build());

        server.expect(requestTo(URL))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36"))
                .andExpect(header("Accept", "application/json, text/plain, */*"))
                .andExpect(header("Accept-Language", "en-US,en;q=0.9"))
                .andExpect(header("Referer", "https://edition.cnn.com/markets/fear-and-greed"))
                .andExpect(header("Origin", "https://edition.cnn.com"))
                .andExpect(request -> assertThat(request.getHeaders().containsHeader("Accept-Encoding")).isFalse())
                .andRespond(withSuccess("""
                        {
                          "fear_and_greed": {
                            "score": 64.2,
                            "rating": "Greed",
                            "timestamp": "2026-07-16T20:00:03+00:00"
                          }
                        }
                        """, MediaType.APPLICATION_JSON));

        var result = adapter.fetch();

        assertThat(result.score().value()).isEqualByComparingTo("64.2");
        assertThat(result.score().rounded()).isEqualTo(64);
        assertThat(result.rating()).isEqualTo(FearGreedRating.GREED);
        assertThat(result.observedAt()).isEqualTo(Instant.parse("2026-07-16T20:00:03Z"));
        server.verify();
    }

    @ParameterizedTest
    @ValueSource(strings = {"150.4", "-3", "100.01"})
    void fetch_rejects_score_outside_0_to_100(String score) {
        CnnFearGreedAdapter adapter = adapterRespondingWith("{\"fear_and_greed\":{\"score\":" + score + ",\"rating\":\"greed\"}}");

        assertThatThrownBy(adapter::fetch).isInstanceOf(IllegalArgumentException.class).hasMessageContaining("0~100");
    }

    @Test
    void fetch_rejects_missing_score() {
        CnnFearGreedAdapter adapter = adapterRespondingWith("{\"fear_and_greed\":{\"rating\":\"greed\"}}");

        assertThatThrownBy(adapter::fetch).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void fetch_derives_rating_from_score_when_label_missing_or_unknown() {
        assertThat(adapterRespondingWith("{\"fear_and_greed\":{\"score\":20.4}}").fetch().rating())
                .isEqualTo(FearGreedRating.EXTREME_FEAR);
        assertThat(adapterRespondingWith("{\"fear_and_greed\":{\"score\":50,\"rating\":\"so-so\"}}").fetch().rating())
                .isEqualTo(FearGreedRating.NEUTRAL);
    }

    @Test
    void fetch_keeps_working_when_timestamp_is_unparseable() {
        var result = adapterRespondingWith("{\"fear_and_greed\":{\"score\":50,\"rating\":\"neutral\",\"timestamp\":\"yesterday\"}}").fetch();

        assertThat(result.observedAt()).isNull();
        assertThat(result.score().value()).isEqualByComparingTo(BigDecimal.valueOf(50));
    }
}
