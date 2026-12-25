package com.kista.tradingcore.broker.adapter.out.toss;

import com.kista.tradingcore.broker.application.port.output.BrokerConnectionTestPort.RegisteredAccount;
import com.kista.tradingcore.broker.adapter.out.internal.TokenCoordinator;
import com.kista.tradingcore.broker.domain.model.BrokerCredentialException;
import com.kista.tradingcore.broker.domain.model.BrokerRateLimitException;
import com.kista.tradingcore.broker.domain.model.toss.TossApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.ResponseCreator;
import org.springframework.web.client.RestClient;

import java.net.SocketTimeoutException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withUnauthorizedRequest;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

@DisplayName("TossAuthApi 단위 테스트")
class TossAuthApiTest {

    TossTokenCache tokenCache; // 실제 client_id 키 메모리 캐시 — 발급·재사용을 HTTP 호출 수로 확인

    RestClient.Builder restClientBuilder;
    MockRestServiceServer server;
    TossAuthApi api;

    private static final UUID ACCOUNT_ID = UUID.fromString("00000000-0000-0000-0000-000000000001");
    private static final String BASE_URL = "https://openapi.tossinvest.com";
    private static final String CLIENT_ID = "test-client-id";
    private static final String CLIENT_SECRET = "test-client-secret";

    @BeforeEach
    void setUp() {
        // baseUrl은 이제 RestClient(=TossConfig 빈)에 고정 — 테스트도 TossConfig와 동일하게 builder에 설정
        restClientBuilder = RestClient.builder().baseUrl(BASE_URL);
        server = MockRestServiceServer.bindTo(restClientBuilder).build();
        tokenCache = new TossTokenCache(Clock.systemUTC());
        api = new TossAuthApi(restClientBuilder.build(), tokenCache);
    }

    private void expectOAuthToken(String accessToken, long expiresIn) {
        server.expect(requestTo(BASE_URL + "/oauth2/token"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withSuccess("""
                        {"access_token":"%s","expires_in":%d}
                        """.formatted(accessToken, expiresIn), MediaType.APPLICATION_JSON));
    }

    private void expectOAuthTokenUnauthorized() {
        server.expect(requestTo(BASE_URL + "/oauth2/token"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withUnauthorizedRequest());
    }

    private void expectAccountsList(String body) {
        server.expect(requestTo(BASE_URL + "/api/v1/accounts"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(body, MediaType.APPLICATION_JSON));
    }

    private void expectAccountsListForbidden() {
        server.expect(requestTo(BASE_URL + "/api/v1/accounts"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.FORBIDDEN));
    }

    @Nested
    @DisplayName("TossAuthApi — getToken")
    class TokenTests {

        @Test
        @DisplayName("캐시 미스 시 OAuth로 발급하고, 같은 client_id 두 번째 호출은 HTTP 없이 캐시 토큰을 쓴다")
        void getToken_cacheMissThenHit() {
            expectOAuthToken("new-token", 86400L);

            String first = api.getToken(ACCOUNT_ID, CLIENT_ID, CLIENT_SECRET);
            String second = api.getToken(UUID.randomUUID(), CLIENT_ID, CLIENT_SECRET);

            // 캐시 키는 계좌가 아니라 client_id — 다른 계좌 id로 불러도 같은 토큰
            assertThat(first).isEqualTo("new-token");
            assertThat(second).isEqualTo("new-token");
            server.verify(); // OAuth 발급 expectation 1건만 소비
        }

        @Test
        @DisplayName("인증 거절(401)이면 BrokerCredentialException throw")
        void getToken_restClientException_throwsInvalidBrokerKeyException() {
            expectOAuthTokenUnauthorized();

            assertThatThrownBy(() -> api.getToken(ACCOUNT_ID, CLIENT_ID, CLIENT_SECRET))
                    .isInstanceOf(BrokerCredentialException.class);
            server.verify();
        }

        // 일시 장애를 자격증명 오류로 보면 전략·계좌 삭제가 미체결 주문을 남긴 채 진행된다
        @Test
        @DisplayName("발급 5xx·연결 실패·토큰 없는 응답은 자격증명 오류가 아니라 일시 실패(TossApiException)")
        void getToken_transientFailure_isNotCredentialError() {
            for (ResponseCreator failure : List.of(
                    withStatus(HttpStatus.SERVICE_UNAVAILABLE),
                    withException(new SocketTimeoutException("read timed out")),
                    withSuccess("{}", MediaType.APPLICATION_JSON))) {
                server.reset();
                server.expect(requestTo(BASE_URL + "/oauth2/token")).andRespond(failure);

                assertThatThrownBy(() -> api.getToken(ACCOUNT_ID, CLIENT_ID, CLIENT_SECRET))
                        .isInstanceOf(TossApiException.class);
                server.verify();
            }
        }

        @Test
        @DisplayName("발급 429는 호출 한도 초과(BrokerRateLimitException)")
        void getToken_tooManyRequests_isRateLimit() {
            server.expect(requestTo(BASE_URL + "/oauth2/token")).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));

            assertThatThrownBy(() -> api.getToken(ACCOUNT_ID, CLIENT_ID, CLIENT_SECRET))
                    .isInstanceOf(BrokerRateLimitException.class);
            server.verify();
        }
    }

    @Test
    @DisplayName("401 복구 — 캐시 토큰이 거절된 토큰과 같고 forceReissue=true면 실제 재발급한다")
    void recoverToken_forceReissue_issuesNewToken() {
        expectOAuthToken("old-token", 86400L);
        expectOAuthToken("reissued-token", 86400L);
        String old = api.getToken(ACCOUNT_ID, CLIENT_ID, CLIENT_SECRET);

        TokenCoordinator.RecoveredToken recovered = api.recoverToken(
                ACCOUNT_ID, CLIENT_ID, CLIENT_SECRET, old, true);

        assertThat(recovered.accessToken()).isEqualTo("reissued-token");
        assertThat(recovered.freshlyIssued()).isTrue();
        assertThat(api.getToken(ACCOUNT_ID, CLIENT_ID, CLIENT_SECRET)).isEqualTo("reissued-token");
        server.verify();
    }

    @Nested
    @DisplayName("연결 테스트가 발급한 토큰을 캐시에 넣는다 (B7)")
    class ConnectionTestCachesToken {

        @Test
        @DisplayName("같은 client_id로 연결 테스트 뒤 다음 API 호출이 재발급 없이 새 토큰을 쓴다")
        void verifyAccount_thenGetToken_usesVerificationTokenWithoutReissue() {
            expectOAuthToken("operating-token", 86400L);
            expectOAuthToken("verification-token", 86400L);
            expectAccountsList("""
                    {"result":[{"accountSeq":42,"accountNo":"1234567890"}]}
                    """);
            assertThat(api.getToken(ACCOUNT_ID, CLIENT_ID, CLIENT_SECRET)).isEqualTo("operating-token");

            // Toss는 같은 client_id 재발급 시 operating-token을 무효화한다
            api.verifyAccount(CLIENT_ID, CLIENT_SECRET, null);

            assertThat(api.getToken(ACCOUNT_ID, CLIENT_ID, CLIENT_SECRET)).isEqualTo("verification-token");
            server.verify(); // OAuth 발급은 2건뿐 — 연결 테스트 뒤 재발급 없음
        }

        @Test
        @DisplayName("운영 토큰이 401로 거절되면 연결 테스트 토큰을 재발급·백오프 없이 쓴다")
        void verifyCredentials_thenRecover_reusesVerificationToken() {
            expectOAuthToken("operating-token", 86400L);
            expectOAuthToken("verification-token", 86400L);
            expectAccountsList("""
                    {"result":[{"accountSeq":42,"accountNo":"1234567890"}]}
                    """);
            String operating = api.getToken(ACCOUNT_ID, CLIENT_ID, CLIENT_SECRET);
            api.verifyCredentials(CLIENT_ID, CLIENT_SECRET);

            TokenCoordinator.RecoveredToken recovered = api.recoverToken(
                    ACCOUNT_ID, CLIENT_ID, CLIENT_SECRET, operating, false);

            assertThat(recovered.accessToken()).isEqualTo("verification-token");
            assertThat(recovered.freshlyIssued()).isFalse();
            server.verify();
        }
    }

    @Nested
    @DisplayName("연결 테스트 발급과 401 복구의 경쟁")
    class VerificationRace {

        @Test
        @DisplayName("연결 테스트 발급 중 들어온 401 복구는 재발급하지 않고 연결 테스트 토큰을 받는다")
        void recoverDuringVerificationIssue_waitsAndReusesVerificationToken() throws Exception {
            // 보호 구간(2초)을 넘긴 운영 토큰이어야 복구가 실제 재발급 경로로 간다 — 이동 가능한 시계
            MovableClock clock = new MovableClock(Instant.parse("2026-12-14T14:30:00Z"));
            RestClient.Builder builder = RestClient.builder().baseUrl(BASE_URL);
            MockRestServiceServer raceServer = MockRestServiceServer.bindTo(builder).ignoreExpectOrder(true).build();
            TossAuthApi raceApi = new TossAuthApi(builder.build(), new TossTokenCache(clock));

            CountDownLatch verificationIssuing = new CountDownLatch(1); // 연결 테스트 OAuth 요청이 Toss에 도착함
            CountDownLatch releaseVerification = new CountDownLatch(1); // 연결 테스트 OAuth 응답을 돌려보냄
            raceServer.expect(requestTo(BASE_URL + "/oauth2/token"))
                    .andRespond(withSuccess("""
                            {"access_token":"operating-token","expires_in":86400}
                            """, MediaType.APPLICATION_JSON));
            raceServer.expect(requestTo(BASE_URL + "/oauth2/token"))
                    .andRespond(request -> {
                        verificationIssuing.countDown();
                        awaitQuietly(releaseVerification);
                        return withSuccess("""
                                {"access_token":"verification-token","expires_in":86400}
                                """, MediaType.APPLICATION_JSON).createResponse(request);
                    });
            raceServer.expect(requestTo(BASE_URL + "/api/v1/accounts"))
                    .andRespond(withSuccess("""
                            {"result":[{"accountSeq":42,"accountNo":"1234567890"}]}
                            """, MediaType.APPLICATION_JSON));
            // 세 번째 OAuth 발급(복구 재발급)은 기대하지 않는다 — 들어오면 MockRestServiceServer가 실패시킨다

            String operating = raceApi.getToken(ACCOUNT_ID, CLIENT_ID, CLIENT_SECRET);
            clock.advance(Duration.ofMinutes(10));

            ExecutorService pool = Executors.newFixedThreadPool(2);
            try {
                Future<?> verification = pool.submit(() -> raceApi.verifyCredentials(CLIENT_ID, CLIENT_SECRET));
                assertThat(verificationIssuing.await(5, TimeUnit.SECONDS)).isTrue();

                // 장 시작 배치가 operating-token으로 401을 받아 복구에 들어온다(Toss는 이미 operating-token을 무효화)
                Future<TokenCoordinator.RecoveredToken> recovery = pool.submit(() -> raceApi.recoverToken(
                        ACCOUNT_ID, CLIENT_ID, CLIENT_SECRET, operating, false));
                Thread.sleep(200); // 복구 스레드가 캐시에 도달할 시간 — 고치기 전에는 이 사이 재발급 요청을 보낸다
                releaseVerification.countDown();

                verification.get(5, TimeUnit.SECONDS);
                TokenCoordinator.RecoveredToken recovered = recovery.get(5, TimeUnit.SECONDS);
                assertThat(recovered.accessToken()).isEqualTo("verification-token");
                assertThat(recovered.freshlyIssued()).isFalse();
            } finally {
                releaseVerification.countDown();
                pool.shutdownNow();
            }
            raceServer.verify();
        }

        @Test
        @DisplayName("연결 테스트 토큰 만료가 5분 이하여도 검증은 성공하고, 무효가 된 운영 토큰은 캐시에서 빠진다")
        void verificationWithShortExpiry_succeedsAndDropsStaleToken() {
            expectOAuthToken("operating-token", 86400L);
            expectOAuthToken("short-lived-token", 200L);
            expectAccountsList("""
                    {"result":[{"accountSeq":42,"accountNo":"1234567890"}]}
                    """);
            expectOAuthToken("next-token", 86400L);
            api.getToken(ACCOUNT_ID, CLIENT_ID, CLIENT_SECRET);

            api.verifyCredentials(CLIENT_ID, CLIENT_SECRET);

            // operating-token은 연결 테스트 발급으로 Toss에서 무효 — 캐시가 그것을 돌려주면 안 된다
            assertThat(api.getToken(ACCOUNT_ID, CLIENT_ID, CLIENT_SECRET)).isEqualTo("next-token");
            server.verify();
        }

        private static void awaitQuietly(CountDownLatch latch) {
            try {
                latch.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    // 테스트용 이동 가능한 시계
    private static final class MovableClock extends Clock {
        private volatile Instant now;

        MovableClock(Instant start) {
            this.now = start;
        }

        void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }

    @Nested
    @DisplayName("BrokerConnectionTestPort — verifyAccount")
    class ConnectionTestTests {

        @Test
        @DisplayName("정상 인증 및 계좌 조회 시 첫 번째 accountSeq 반환")
        void verifyAccount_success_returnsSeq() {
            expectOAuthToken("temp-token", 86400L);
            expectAccountsList("""
                    {"result":[{"accountSeq":42,"accountNo":"1234567890"}]}
                    """);

            String result = api.verifyAccount(CLIENT_ID, CLIENT_SECRET, null).brokerAccountCode();

            assertThat(result).isEqualTo("42");
            server.verify();
        }

        @Test
        @DisplayName("OAuth 인증 실패 시 BrokerCredentialException throw")
        void verifyAccount_authFails_throwsInvalidBrokerKeyException() {
            expectOAuthTokenUnauthorized();

            assertThatThrownBy(() -> api.verifyAccount(CLIENT_ID, CLIENT_SECRET, null))
                    .isInstanceOf(BrokerCredentialException.class);
            server.verify();
        }

        @Test
        @DisplayName("계좌 목록 비어있으면 BrokerCredentialException throw")
        void verifyAccount_emptyAccounts_throwsInvalidBrokerKeyException() {
            expectOAuthToken("temp-token", 86400L);
            expectAccountsList("""
                    {"result":[]}
                    """);

            assertThatThrownBy(() -> api.verifyAccount(CLIENT_ID, CLIENT_SECRET, null))
                    .isInstanceOf(BrokerCredentialException.class);
            server.verify();
        }

        @Test
        @DisplayName("계좌 조회가 권한 거절(403)이면 BrokerCredentialException throw")
        void verifyAccount_accountsFetchFails_throwsInvalidBrokerKeyException() {
            expectOAuthToken("temp-token", 86400L);
            expectAccountsListForbidden();

            assertThatThrownBy(() -> api.verifyAccount(CLIENT_ID, CLIENT_SECRET, null))
                    .isInstanceOf(BrokerCredentialException.class);
            server.verify();
        }

        @Test
        @DisplayName("입력한 계좌번호와 같은 계좌의 accountSeq를 고른다 — 하이픈은 무시")
        void verifyAccount_picksMatchingAccount() {
            expectOAuthToken("temp-token", 86400L);
            expectAccountsList("""
                    {"result":[{"accountSeq":1,"accountNo":"99999999999"},{"accountSeq":42,"accountNo":"12345678901"}]}
                    """);

            assertThat(api.verifyAccount(CLIENT_ID, CLIENT_SECRET, "123-45-678901").brokerAccountCode()).isEqualTo("42");
            server.verify();
        }

        @Test
        @DisplayName("가려진 계좌번호는 보이는 자리만 대조한다")
        void verifyAccount_maskedAccountNo_comparesVisibleDigits() {
            expectOAuthToken("temp-token", 86400L);
            expectAccountsList("""
                    {"result":[{"accountSeq":1,"accountNo":"123-45-****99"},{"accountSeq":42,"accountNo":"123-45-****01"}]}
                    """);

            assertThat(api.verifyAccount(CLIENT_ID, CLIENT_SECRET, "123-45-678901").brokerAccountCode()).isEqualTo("42");
        }

        @Test
        @DisplayName("가려진 번호가 여러 계좌와 맞으면 아무 계좌나 고르지 않고 거절한다")
        void verifyAccount_ambiguousMask_rejected() {
            expectOAuthToken("temp-token", 86400L);
            expectAccountsList("""
                    {"result":[{"accountSeq":1,"accountNo":"*******8901"},{"accountSeq":42,"accountNo":"*******8901"}]}
                    """);

            assertThatThrownBy(() -> api.verifyAccount(CLIENT_ID, CLIENT_SECRET, "123-45-678901"))
                    .isInstanceOf(IllegalArgumentException.class);
        }

        @Test
        @DisplayName("이 키의 계좌가 아닌 계좌번호는 거절하고, 문구에 실제 번호를 싣지 않는다")
        void verifyAccount_noMatchingAccount_rejected() {
            expectOAuthToken("temp-token", 86400L);
            expectAccountsList("""
                    {"result":[{"accountSeq":42,"accountNo":"12345678901"}]}
                    """);

            assertThatThrownBy(() -> api.verifyAccount(CLIENT_ID, CLIENT_SECRET, "123-45-000000"))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("계좌번호")
                    .hasMessageNotContaining("12345678901");
        }

        @Test
        @DisplayName("키 교체 검증은 새 키의 계좌 중 accountSeq와 계좌번호가 모두 같은 것이 있을 때만 통과한다 — accountSeq는 사용자마다 1부터 매긴 순번일 수 있다")
        void verifyRegistered_requiresSameSeqAndAccountNo() {
            RegisteredAccount registered = new RegisteredAccount("123-45-678901", "1");
            stubAccounts("{\"accountSeq\":1,\"accountNo\":\"12345678901\"}");
            api.verifyRegistered(CLIENT_ID, CLIENT_SECRET, registered);

            // 다른 사람의 키 — 순번은 같고 번호가 다르다 / 같은 번호인데 순번이 다르다
            for (String other : List.of("{\"accountSeq\":1,\"accountNo\":\"99999999999\"}", "{\"accountSeq\":2,\"accountNo\":\"12345678901\"}")) {
                server.reset();
                stubAccounts(other);
                assertThatThrownBy(() -> api.verifyRegistered(CLIENT_ID, CLIENT_SECRET, registered))
                        .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("다른 계좌")
                        .hasMessageNotContaining("99999999999");
            }
        }

        private void stubAccounts(String account) {
            expectOAuthToken("temp-token", 86400L);
            expectAccountsList("{\"result\":[" + account + "]}");
        }

        @Test
        @DisplayName("계좌 조회 5xx는 일시 실패, 429는 호출 한도 초과 — 키 오류로 안내하지 않는다")
        void verifyAccount_transientFailure_isNotCredentialError() {
            expectOAuthToken("temp-token", 86400L);
            server.expect(requestTo(BASE_URL + "/api/v1/accounts")).andRespond(withStatus(HttpStatus.BAD_GATEWAY));
            assertThatThrownBy(() -> api.verifyAccount(CLIENT_ID, CLIENT_SECRET, null))
                    .isInstanceOf(TossApiException.class);

            server.reset();
            expectOAuthToken("temp-token", 86400L);
            server.expect(requestTo(BASE_URL + "/api/v1/accounts")).andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS));
            assertThatThrownBy(() -> api.verifyAccount(CLIENT_ID, CLIENT_SECRET, null))
                    .isInstanceOf(BrokerRateLimitException.class);
            server.verify();
        }
    }
}
