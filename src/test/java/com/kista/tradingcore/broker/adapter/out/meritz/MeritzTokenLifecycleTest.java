package com.kista.tradingcore.broker.adapter.out.meritz;

import com.kista.shared.kernel.Broker;
import com.kista.tradingcore.broker.adapter.out.internal.CallIntervalGate;
import com.kista.tradingcore.broker.adapter.out.internal.DbTokenCoordinator;
import com.kista.tradingcore.broker.adapter.out.internal.IssuedToken;
import com.kista.tradingcore.broker.adapter.out.persistence.BrokerTokenStore;
import com.kista.tradingcore.broker.domain.model.BrokerAccountRef;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;

// 메리츠 토큰 수명 규칙 — 저장 방식(DB·메모리)과 무관하게 지켜야 하는 동작을 MeritzAuthApi 경계에서 고정한다
@DisplayName("메리츠 토큰 수명 — 만료 1분 전 재발급·만료 없음 미캐시·거절 복구·동시 발급 1회")
class MeritzTokenLifecycleTest {

    private static final BrokerAccountRef ACCOUNT =
            new BrokerAccountRef(UUID.fromString("00000000-0000-0000-0000-0000000000a1"), "app-key", "secret", null, null, Broker.MERITZ);

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-29T00:00:00Z"));
    private ScriptedAuthApi authApi;

    @BeforeEach
    void setUp() {
        authApi = new ScriptedAuthApi(new DbTokenCoordinator(new InMemoryTokenStore(), clock), clock);
    }

    @Test
    @DisplayName("캐시 토큰은 만료 1분 전까지 재사용하고, 남은 시간이 1분이 되면 재발급한다")
    void reuses_cached_token_until_one_minute_before_expiry() {
        authApi.willIssue("t1", 3600).willIssue("t2", 3600);

        assertThat(authApi.getToken(ACCOUNT)).isEqualTo("t1");
        clock.advance(Duration.ofSeconds(3600 - 61)); // 남은 61초
        assertThat(authApi.getToken(ACCOUNT)).isEqualTo("t1");
        assertThat(authApi.issueCount()).isEqualTo(1);

        clock.advance(Duration.ofSeconds(1)); // 남은 60초 — 재발급 구간
        assertThat(authApi.getToken(ACCOUNT)).isEqualTo("t2");
        assertThat(authApi.issueCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("만료가 1분 이하로 남은 토큰은 받은 호출에만 쓰고 다음 호출에서 다시 발급한다")
    void token_expiring_within_one_minute_is_not_reused() {
        authApi.willIssue("short", 60).willIssue("next", 3600);

        assertThat(authApi.getToken(ACCOUNT)).isEqualTo("short");
        assertThat(authApi.getToken(ACCOUNT)).isEqualTo("next");
        assertThat(authApi.issueCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("만료 정보가 없는 토큰(0초)은 캐시하지 않는다")
    void token_without_expiry_is_not_cached() {
        authApi.willIssue("no-expiry", 0).willIssue("again", 0);

        assertThat(authApi.getToken(ACCOUNT)).isEqualTo("no-expiry");
        assertThat(authApi.getToken(ACCOUNT)).isEqualTo("again");
        assertThat(authApi.issueCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("거절된 토큰이 캐시 토큰이면 재발급하고, 이후 호출은 새 토큰을 재사용한다")
    void recover_reissues_when_rejected_token_is_cached() {
        authApi.willIssue("t1", 3600).willIssue("t2", 3600);
        authApi.getToken(ACCOUNT);

        assertThat(authApi.recoverToken(ACCOUNT, "t1").accessToken()).isEqualTo("t2");
        assertThat(authApi.getToken(ACCOUNT)).isEqualTo("t2");
        assertThat(authApi.issueCount()).isEqualTo(2);
    }

    @Test
    @DisplayName("거절된 토큰이 이미 바뀐 옛 토큰이면 재발급하지 않고 캐시 토큰을 준다")
    void recover_keeps_newer_cached_token() {
        authApi.willIssue("t1", 3600);
        authApi.getToken(ACCOUNT);

        assertThat(authApi.recoverToken(ACCOUNT, "stale").accessToken()).isEqualTo("t1");
        assertThat(authApi.issueCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("캐시가 비어 있을 때 거절 복구는 새로 발급한다")
    void recover_issues_when_cache_is_empty() {
        authApi.willIssue("t1", 3600);

        assertThat(authApi.recoverToken(ACCOUNT, "rejected").accessToken()).isEqualTo("t1");
        assertThat(authApi.issueCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("빈 캐시에 동시에 들어온 요청은 한 번만 발급하고 모두 같은 토큰을 받는다")
    void concurrent_obtain_issues_once() throws Exception {
        authApi.willIssue("t1", 3600).slowFirstIssue();

        List<String> tokens = runConcurrently(8, () -> authApi.getToken(ACCOUNT));

        assertThat(tokens).containsOnly("t1");
        assertThat(authApi.issueCount()).isEqualTo(1);
    }

    @Test
    @DisplayName("여러 스레드가 같은 토큰을 거절당해도 한 번만 재발급하고, 받은 새 토큰을 다시 버리지 않는다")
    void concurrent_recover_of_same_rejected_token_reissues_once() throws Exception {
        authApi.willIssue("t1", 3600).willIssue("t2", 3600);
        authApi.getToken(ACCOUNT);
        authApi.slowNextIssue();

        List<String> tokens = runConcurrently(8, () -> authApi.recoverToken(ACCOUNT, "t1").accessToken());

        assertThat(tokens).containsOnly("t2");
        assertThat(authApi.issueCount()).isEqualTo(2);
        assertThat(authApi.getToken(ACCOUNT)).isEqualTo("t2");
    }

    @Test
    @DisplayName("요청이 EGW00123으로 거절되면 1회 재발급한 토큰으로 다시 보낸다")
    void rejected_request_is_resent_once_with_reissued_token() {
        authApi.willIssue("t1", 3600).willIssue("t2", 3600);
        RestClient.Builder builder = RestClient.builder().baseUrl("https://meritz.test");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
        MeritzHttpClient client = new MeritzHttpClient(builder.build(), authApi, JsonMapper.builder().build(),
                new CallIntervalGate(0, 20_000), 1, new SimpleMeterRegistry());
        String path = "/accounts/v1/me/overseas/holdings";
        server.expect(requestTo("https://meritz.test" + path)).andExpect(method(HttpMethod.GET))
                .andExpect(header("authorization", "Bearer t1"))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR).contentType(MediaType.APPLICATION_JSON)
                        .body("{\"rsp_cd\":\"EGW00123\",\"rsp_msg\":\"m\"}"));
        server.expect(requestTo("https://meritz.test" + path)).andExpect(header("authorization", "Bearer t2"))
                .andRespond(withStatus(HttpStatus.OK).contentType(MediaType.APPLICATION_JSON).body("{\"rsp_cd\":\"0000\"}"));

        assertThat(client.get(path, ACCOUNT, new LinkedMultiValueMap<>()).rspCd()).isEqualTo("0000");
        server.verify();
        assertThat(authApi.issueCount()).isEqualTo(2);
    }

    private static <T> List<T> runConcurrently(int threads, java.util.concurrent.Callable<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return task.call();
                }));
            }
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> f : futures) results.add(f.get(10, TimeUnit.SECONDS));
            return results;
        } finally {
            pool.shutdownNow();
        }
    }

    // 발급 응답을 차례로 돌려주는 MeritzAuthApi — HTTP 대신 issue()만 바꾼다
    private static final class ScriptedAuthApi extends MeritzAuthApi {
        private final List<IssuedToken> script = new ArrayList<>();
        private final AtomicInteger issued = new AtomicInteger();
        private volatile boolean slowNext;

        ScriptedAuthApi(DbTokenCoordinator coordinator, Clock clock) {
            super(null, JsonMapper.builder().build(), coordinator, clock);
        }

        ScriptedAuthApi willIssue(String token, long expiresInSeconds) {
            script.add(new IssuedToken(token, expiresInSeconds));
            return this;
        }

        ScriptedAuthApi slowFirstIssue() {
            slowNext = true;
            return this;
        }

        void slowNextIssue() {
            slowNext = true;
        }

        int issueCount() {
            return issued.get();
        }

        @Override
        IssuedToken issue(String appKey, String secretKey) {
            int n = issued.getAndIncrement();
            if (slowNext) {
                slowNext = false;
                sleep(200); // 다른 스레드가 락 앞에 줄을 서게 한다
            }
            return script.get(n);
        }

        private static void sleep(long millis) {
            try {
                Thread.sleep(millis);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    // 저장 방식을 옮기기 전 기준선 — DB 대신 메모리에서 BrokerTokenStore 계약만 흉내 낸다
    private static final class InMemoryTokenStore extends BrokerTokenStore {
        private record Entry(String token, OffsetDateTime expiresAt) {}
        private final ConcurrentMap<UUID, Entry> store = new ConcurrentHashMap<>();

        InMemoryTokenStore() {
            super(null);
        }

        @Override
        public Optional<String> findValidToken(UUID accountId, OffsetDateTime threshold) {
            return Optional.ofNullable(store.get(accountId)).filter(e -> e.expiresAt().isAfter(threshold)).map(Entry::token);
        }

        @Override
        public void saveToken(UUID accountId, String accessToken, OffsetDateTime expiresAt) {
            store.put(accountId, new Entry(accessToken, expiresAt));
        }

        @Override
        public void invalidateToken(UUID accountId, String rejectedAccessToken, OffsetDateTime invalidatedAt) {
            store.computeIfPresent(accountId, (k, e) -> e.token().equals(rejectedAccessToken) ? null : e);
        }
    }

    private static final class MutableClock extends Clock {
        private volatile Instant now;

        MutableClock(Instant start) {
            this.now = start;
        }

        void advance(Duration d) {
            now = now.plus(d);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("Asia/Seoul");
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
}
