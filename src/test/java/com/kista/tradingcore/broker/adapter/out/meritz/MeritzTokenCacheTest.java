package com.kista.tradingcore.broker.adapter.out.meritz;

import com.kista.shared.support.FixedClockTestConfig;
import com.kista.tradingcore.broker.adapter.out.internal.IssuedToken;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

import static org.assertj.core.api.Assertions.assertThat;

// appKey 키와 시크릿 지문 규칙 — 수명 규칙(만료 1분 전·동시 발급·거절 복구)은 MeritzTokenLifecycleTest가 고정한다
@DisplayName("MeritzTokenCache — appKey 키·시크릿 지문")
class MeritzTokenCacheTest {

    private final MeritzTokenCache cache = new MeritzTokenCache(FixedClockTestConfig.FIXED);

    @Test
    @DisplayName("같은 appKey·시크릿이면 한 번 발급한 토큰을 나눠 쓴다")
    void same_app_key_shares_token() {
        ScriptedIssuer issuer = new ScriptedIssuer("t1");

        assertThat(cache.obtain("ak", "sk", issuer)).isEqualTo("t1");
        assertThat(cache.obtain("ak", "sk", issuer)).isEqualTo("t1");
        assertThat(issuer.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("키 교체로 새 appKey가 되면 옛 토큰을 쓰지 않고 새로 발급한다")
    void new_app_key_issues_its_own_token() {
        assertThat(cache.obtain("old-ak", "sk", new ScriptedIssuer("old"))).isEqualTo("old");

        ScriptedIssuer issuer = new ScriptedIssuer("new");
        assertThat(cache.obtain("new-ak", "sk", issuer)).isEqualTo("new");
        assertThat(issuer.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("같은 appKey에 시크릿만 바뀌면 캐시 미스로 보고 새 시크릿으로 발급한다")
    void changed_secret_misses_cache() {
        cache.obtain("ak", "old-sk", new ScriptedIssuer("t1"));

        ScriptedIssuer issuer = new ScriptedIssuer("t2");
        assertThat(cache.obtain("ak", "new-sk", issuer)).isEqualTo("t2");
        assertThat(cache.obtain("ak", "new-sk", issuer)).isEqualTo("t2");
        assertThat(issuer.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("거절 복구가 받은 토큰을 캐시할 수 없으면 거절된 토큰도 버려 다음 호출이 다시 발급한다")
    void uncacheable_recovery_drops_rejected_token() {
        cache.obtain("ak", "sk", new ScriptedIssuer("t1"));

        assertThat(cache.recover("ak", "sk", "t1", () -> new IssuedToken("no-expiry", 0)).accessToken()).isEqualTo("no-expiry");

        ScriptedIssuer issuer = new ScriptedIssuer("t2");
        assertThat(cache.obtain("ak", "sk", issuer)).isEqualTo("t2");
        assertThat(issuer.count()).isEqualTo(1);
    }

    @Test
    @DisplayName("복구 결과는 재사용이면 freshlyIssued=false, 실제 발급이면 true")
    void recover_reports_whether_it_issued() {
        cache.obtain("ak", "sk", new ScriptedIssuer("t1"));

        assertThat(cache.recover("ak", "sk", "stale", new ScriptedIssuer("x")).freshlyIssued()).isFalse();
        assertThat(cache.recover("ak", "sk", "t1", new ScriptedIssuer("t2")).freshlyIssued()).isTrue();
    }

    private static final class ScriptedIssuer implements Supplier<IssuedToken> {
        private final Deque<String> tokens;
        private final AtomicInteger count = new AtomicInteger();

        ScriptedIssuer(String... tokens) {
            this.tokens = new ArrayDeque<>(List.of(tokens));
        }

        int count() {
            return count.get();
        }

        @Override
        public IssuedToken get() {
            count.incrementAndGet();
            return new IssuedToken(tokens.removeFirst(), 3600);
        }
    }
}
