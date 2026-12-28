package com.kista.tradingcore.broker.adapter.out.meritz;

import com.kista.shared.support.FixedClockTestConfig;
import com.kista.tradingcore.broker.domain.model.BrokerAccountVerification;
import com.kista.tradingcore.broker.domain.model.BrokerCredentialException;
import com.kista.tradingcore.broker.domain.model.BrokerPermissionDeniedException;
import com.kista.tradingcore.broker.domain.model.BrokerRateLimitException;
import com.kista.tradingcore.broker.domain.model.meritz.MeritzApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

@ExtendWith(MockitoExtension.class)
class MeritzAuthApiTest {

    private static final String BASE = "https://meritz.test";
    private static final Clock CLOCK = FixedClockTestConfig.FIXED;
    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    @Mock MeritzTokenCache tokenCache;

    private MockRestServiceServer server;
    private MeritzAuthApi authApi;

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder().baseUrl(BASE);
        server = MockRestServiceServer.bindTo(builder).build();
        authApi = new MeritzAuthApi(builder.build(), JsonMapper.builder().build(), tokenCache, CLOCK);
    }

    private void tokenResponse(String expiresDate) {
        server.expect(requestTo(BASE + "/oauth2/token")).andExpect(method(HttpMethod.POST))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_FORM_URLENCODED))
                .andExpect(content().formDataContains(java.util.Map.of(
                        "grant_type", "client_credentials", "client_id", "key", "client_secret", "sec", "scope", "login")))
                .andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"access_token\":\"tok\",\"token_type\":\"Bearer\",\"expires_in\":43200,\"expires_date\":\"" + expiresDate + "\"}"));
    }

    @Test
    void expiry_uses_expires_date_not_expires_in() {
        tokenResponse(LocalDateTime.now(CLOCK).plusMinutes(10).format(FMT));

        var issued = authApi.issue("key", "sec");

        assertThat(issued.accessToken()).isEqualTo("tok");
        assertThat(issued.expiresInSeconds()).isCloseTo(600L, within(5L));
    }

    private void tokenResponseBody(String body) {
        server.expect(requestTo(BASE + "/oauth2/token")).andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON).body(body));
    }

    @Test
    void expiry_falls_back_to_expires_in_when_expires_date_missing() {
        tokenResponseBody("{\"access_token\":\"tok\",\"token_type\":\"Bearer\",\"expires_in\":43200}");

        var issued = authApi.issue("key", "sec");

        assertThat(issued.accessToken()).isEqualTo("tok");
        assertThat(issued.expiresInSeconds()).isCloseTo(43200L, within(5L));
    }

    @Test
    void token_without_any_expiry_is_issued_with_zero_seconds_so_it_is_not_cached() {
        // 만료 정보가 둘 다 없으면 만료를 지어내지 않는다 — 0초로 넘겨 MeritzTokenCache가 저장하지 않게 한다
        tokenResponseBody("{\"access_token\":\"tok\",\"token_type\":\"Bearer\"}");

        var issued = authApi.issue("key", "sec");

        assertThat(issued.accessToken()).isEqualTo("tok");
        assertThat(issued.expiresInSeconds()).isZero();
    }

    @Test
    void malformed_expires_date_is_meritz_api_exception() {
        tokenResponse("not-a-date");

        assertThatThrownBy(() -> authApi.issue("key", "sec")).isInstanceOf(MeritzApiException.class);
    }

    @Test
    void verify_account_rate_limited_is_rate_limit_exception() {
        tokenResponse(LocalDateTime.now(CLOCK).plusHours(12).format(FMT));
        server.expect(requestTo(BASE + "/accounts/v1/me/overseas/currencies"))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"rsp_cd\":\"EGW00200\",\"rsp_msg\":\"한도\"}"));

        assertThatThrownBy(() -> authApi.verifyAccount("key", "sec", null)).isInstanceOf(BrokerRateLimitException.class);
    }

    @Test
    void invalid_client_id_is_credential_exception() {
        server.expect(requestTo(BASE + "/oauth2/token"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error_code\":\"EGW00103\",\"error_description\":\"유효하지 않은 AppKey입니다.\"}"));

        assertThatThrownBy(() -> authApi.issue("key", "sec")).isInstanceOf(BrokerCredentialException.class);
    }

    @Test
    void blank_app_key_is_credential_exception_before_cache() {
        com.kista.tradingcore.broker.domain.model.BrokerAccountRef blank = new com.kista.tradingcore.broker.domain.model.BrokerAccountRef(
                UUID.randomUUID(), " ", "sec", null, null, com.kista.shared.kernel.Broker.MERITZ);

        assertThatThrownBy(() -> authApi.getToken(blank)).isInstanceOf(BrokerCredentialException.class);
        assertThatThrownBy(() -> authApi.recoverToken(blank, "tok")).isInstanceOf(BrokerCredentialException.class);
        verifyNoInteractions(tokenCache);
    }

    @Test
    void verify_credentials_only_issues_token() {
        tokenResponse(LocalDateTime.now(CLOCK).plusHours(12).format(FMT));

        authApi.verifyCredentials("key", "sec");

        server.verify(); // 토큰 발급만 하고 캐시에는 넣지 않는다
        verifyNoInteractions(tokenCache);
    }

    @Test
    void verify_account_returns_null_codes() {
        tokenResponse(LocalDateTime.now(CLOCK).plusHours(12).format(FMT));
        server.expect(requestTo(BASE + "/accounts/v1/me/overseas/currencies")).andExpect(method(HttpMethod.GET))
                .andExpect(header("authorization", "Bearer tok"))
                .andExpect(header("mac_address", "0242AC110002"))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"rsp_cd\":\"5766\",\"data\":[{\"crcd\":\"USD\",\"frcr_amt\":\"1.0\"}]}"));

        assertThat(authApi.verifyAccount("key", "sec", null)).isEqualTo(new BrokerAccountVerification(null));
        server.verify();
    }

    @Test
    void verify_account_without_permission_is_permission_denied() {
        tokenResponse(LocalDateTime.now(CLOCK).plusHours(12).format(FMT));
        server.expect(requestTo(BASE + "/accounts/v1/me/overseas/currencies"))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"rsp_cd\":\"EGW00202\",\"rsp_msg\":\"권한 없음\"}"));

        assertThatThrownBy(() -> authApi.verifyAccount("key", "sec", null)).isInstanceOf(BrokerPermissionDeniedException.class);
    }
}
