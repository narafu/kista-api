package com.kista.tradingcore.broker.adapter.out.toss;

import com.kista.tradingcore.broker.adapter.out.internal.TokenCoordinator.IssuedToken;
import com.kista.tradingcore.broker.adapter.out.internal.TokenCoordinator.RecoveredToken;
import com.kista.tradingcore.broker.adapter.out.internal.TokenCoordinator.TokenIssuer;
import com.kista.tradingcore.broker.domain.model.toss.TossApiException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("TossTokenCache — client_id 키 메모리 토큰 캐시")
class TossTokenCacheTest {

    private static final String CLIENT_ID = "client-a";

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-14T00:00:00Z"));
    private final TossTokenCache cache = new TossTokenCache(clock);

    // 호출마다 token-1, token-2 … 를 발급하고 발급 횟수를 센다
    private static final class CountingIssuer implements TokenIssuer {
        private final AtomicInteger count = new AtomicInteger();
        private final long expiresIn;

        CountingIssuer(long expiresIn) {
            this.expiresIn = expiresIn;
        }

        @Override
        public IssuedToken issue() {
            return new IssuedToken("token-" + count.incrementAndGet(), expiresIn);
        }

        int count() {
            return count.get();
        }
    }

    @Test
    @DisplayName("한 번 발급한 토큰을 만료 5분 전까지 재사용하고, 그 뒤 재발급한다")
    void obtain_reusesUntilMarginThenReissues() {
        CountingIssuer issuer = new CountingIssuer(3600);

        assertThat(cache.obtain(CLIENT_ID, issuer)).isEqualTo("token-1");
        clock.advance(Duration.ofMinutes(54));
        assertThat(cache.obtain(CLIENT_ID, issuer)).isEqualTo("token-1");
        clock.advance(Duration.ofMinutes(1)); // 발급 55분 뒤 = 만료 5분 전
        assertThat(cache.obtain(CLIENT_ID, issuer)).isEqualTo("token-2");
        assertThat(issuer.count()).isEqualTo(2);
    }

    @Test
    @DisplayName("client_id가 다르면 캐시를 공유하지 않는다")
    void obtain_separatesClientIds() {
        CountingIssuer issuer = new CountingIssuer(86400);

        assertThat(cache.obtain("client-a", issuer)).isEqualTo("token-1");
        assertThat(cache.obtain("client-b", issuer)).isEqualTo("token-2");
        assertThat(cache.obtain("client-a", issuer)).isEqualTo("token-1");
    }

    @Test
    @DisplayName("만료가 5분 이하인 토큰은 캐시하지 않고 거부한다")
    void obtain_rejectsTooShortExpiry() {
        CountingIssuer issuer = new CountingIssuer(300);

        assertThatThrownBy(() -> cache.obtain(CLIENT_ID, issuer)).isInstanceOf(TossApiException.class);
        assertThatThrownBy(() -> cache.obtain(CLIENT_ID, issuer)).isInstanceOf(TossApiException.class);
        assertThat(issuer.count()).isEqualTo(2);
    }

    @Test
    @DisplayName("같은 client_id 동시 첫 호출은 한 번만 발급한다")
    void obtain_concurrentCallsIssueOnce() throws Exception {
        AtomicInteger issued = new AtomicInteger();
        CountDownLatch inIssue = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        TokenIssuer slowIssuer = () -> {
            issued.incrementAndGet();
            inIssue.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new IssuedToken("shared-token", 86400);
        };
        ExecutorService pool = Executors.newFixedThreadPool(8);
        try {
            List<Future<String>> results = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                results.add(pool.submit(() -> cache.obtain(CLIENT_ID, slowIssuer)));
            }
            inIssue.await();
            release.countDown();
            for (Future<String> result : results) {
                assertThat(result.get()).isEqualTo("shared-token");
            }
        } finally {
            pool.shutdownNow();
        }
        assertThat(issued.get()).isEqualTo(1);
    }

    @Test
    @DisplayName("401 복구 — 캐시가 이미 다른 토큰이면 재발급 없이 그 토큰을 쓴다(전파 대기 없음)")
    void recover_reusesNewerCachedToken() {
        CountingIssuer issuer = new CountingIssuer(86400);
        cache.obtain(CLIENT_ID, issuer);

        RecoveredToken recovered = cache.recover(CLIENT_ID, "stale-token", issuer, false);

        assertThat(recovered).isEqualTo(new RecoveredToken("token-1", false));
        assertThat(issuer.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("401 복구 — 방금(2초 안) 발급한 토큰이 거절되면 같은 토큰으로 전파 대기 재시도를 시킨다")
    void recover_recentlyIssued_returnsSameTokenForBackoff() {
        CountingIssuer issuer = new CountingIssuer(86400);
        String token = cache.obtain(CLIENT_ID, issuer);
        clock.advance(Duration.ofMillis(1500));

        RecoveredToken recovered = cache.recover(CLIENT_ID, token, issuer, false);

        assertThat(recovered).isEqualTo(new RecoveredToken(token, true));
        assertThat(issuer.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("401 복구 — 보호 구간(2초)이 지난 같은 토큰이 거절되면 재발급한다")
    void recover_oldToken_reissues() {
        CountingIssuer issuer = new CountingIssuer(86400);
        String token = cache.obtain(CLIENT_ID, issuer);
        clock.advance(Duration.ofSeconds(2));

        RecoveredToken recovered = cache.recover(CLIENT_ID, token, issuer, false);

        assertThat(recovered).isEqualTo(new RecoveredToken("token-2", true));
        assertThat(cache.obtain(CLIENT_ID, issuer)).isEqualTo("token-2");
    }

    @Test
    @DisplayName("401 복구 — forceReissue=true면 보호 구간 안이어도 재발급한다")
    void recover_forceReissue_reissuesWithinWindow() {
        CountingIssuer issuer = new CountingIssuer(86400);
        String token = cache.obtain(CLIENT_ID, issuer);

        RecoveredToken recovered = cache.recover(CLIENT_ID, token, issuer, true);

        assertThat(recovered).isEqualTo(new RecoveredToken("token-2", true));
    }

    @Test
    @DisplayName("401 복구 — 캐시가 비어 있으면(재시작 직후 등) 재발급한다")
    void recover_emptyCache_reissues() {
        CountingIssuer issuer = new CountingIssuer(86400);

        RecoveredToken recovered = cache.recover(CLIENT_ID, "token-from-before-restart", issuer, false);

        assertThat(recovered).isEqualTo(new RecoveredToken("token-1", true));
    }

    @Test
    @DisplayName("검증 발급 토큰을 다음 obtain이 재발급 없이 쓴다")
    void issueForVerification_thenObtain_usesVerificationToken() {
        CountingIssuer issuer = new CountingIssuer(86400);
        cache.obtain(CLIENT_ID, issuer);

        String verified = cache.issueForVerification(
                CLIENT_ID, () -> new IssuedToken("verification-token", 86400), token -> token);

        assertThat(verified).isEqualTo("verification-token");
        assertThat(cache.obtain(CLIENT_ID, issuer)).isEqualTo("verification-token");
        assertThat(issuer.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("검증 발급 토큰 만료가 5분 이하면 캐시하지 않고 이전 토큰도 버린다")
    void issueForVerification_shortExpiry_dropsCachedToken() {
        CountingIssuer issuer = new CountingIssuer(86400);
        cache.obtain(CLIENT_ID, issuer);

        String verified = cache.issueForVerification(
                CLIENT_ID, () -> new IssuedToken("short-token", 300), token -> token);

        assertThat(verified).isEqualTo("short-token");
        assertThat(cache.obtain(CLIENT_ID, issuer)).isEqualTo("token-2");
    }

    @Test
    @DisplayName("검증 계좌 조회가 오래 걸려도 배치의 401 복구·조회는 락을 기다리지 않고 검증 토큰을 바로 쓴다")
    void issueForVerification_slowVerify_doesNotBlockBatch() throws Exception {
        CountingIssuer issuer = new CountingIssuer(86400);
        String batchToken = cache.obtain(CLIENT_ID, issuer);
        CountDownLatch inVerify = new CountDownLatch(1);
        CountDownLatch releaseVerify = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(3);
        try {
            Future<String> verification = pool.submit(() -> cache.issueForVerification(
                    CLIENT_ID,
                    () -> new IssuedToken("verification-token", 86400),
                    token -> {
                        inVerify.countDown();
                        try {
                            releaseVerify.await(); // 계좌 조회가 읽기 타임아웃까지 걸리는 상황
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        return token;
                    }));
            assertThat(inVerify.await(5, TimeUnit.SECONDS)).isTrue();

            // 검증 발급으로 무효가 된 배치 토큰의 401 복구, 같은 키의 다음 조회
            Future<RecoveredToken> recovered = pool.submit(() -> cache.recover(CLIENT_ID, batchToken, issuer, false));
            Future<String> obtained = pool.submit(() -> cache.obtain(CLIENT_ID, issuer));

            assertThat(recovered.get(2, TimeUnit.SECONDS)).isEqualTo(new RecoveredToken("verification-token", false));
            assertThat(obtained.get(2, TimeUnit.SECONDS)).isEqualTo("verification-token");
            assertThat(issuer.count()).isEqualTo(1);

            releaseVerify.countDown();
            assertThat(verification.get(5, TimeUnit.SECONDS)).isEqualTo("verification-token");
        } finally {
            releaseVerify.countDown();
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("검증 발급 중 들어온 배치 401 복구는 발급이 끝날 때까지 기다렸다가 재발급 없이 검증 토큰을 쓴다")
    void issueForVerification_recoverDuringIssue_waitsAndReusesVerificationToken() throws Exception {
        CountingIssuer issuer = new CountingIssuer(86400);
        String batchToken = cache.obtain(CLIENT_ID, issuer);
        CountDownLatch inIssue = new CountDownLatch(1);
        CountDownLatch releaseIssue = new CountDownLatch(1);
        TokenIssuer slowVerificationIssuer = () -> {
            inIssue.countDown();
            try {
                releaseIssue.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return new IssuedToken("verification-token", 86400);
        };
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<String> verification = pool.submit(() -> cache.issueForVerification(
                    CLIENT_ID, slowVerificationIssuer, token -> token));
            assertThat(inIssue.await(5, TimeUnit.SECONDS)).isTrue();
            Future<RecoveredToken> recovered = pool.submit(() -> cache.recover(CLIENT_ID, batchToken, issuer, false));

            releaseIssue.countDown();

            assertThat(recovered.get(5, TimeUnit.SECONDS)).isEqualTo(new RecoveredToken("verification-token", false));
            assertThat(verification.get(5, TimeUnit.SECONDS)).isEqualTo("verification-token");
            assertThat(issuer.count()).isEqualTo(1);
        } finally {
            releaseIssue.countDown();
            pool.shutdownNow();
        }
    }

    // 테스트용 이동 가능한 시계
    private static final class MutableClock extends Clock {
        private Instant now;

        MutableClock(Instant start) {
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
}
