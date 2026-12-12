package com.kista.tradingcore.broker.adapter.out.toss;

import com.kista.tradingcore.broker.adapter.out.internal.TokenCoordinator.IssuedToken;
import com.kista.tradingcore.broker.adapter.out.internal.TokenCoordinator.RecoveredToken;
import com.kista.tradingcore.broker.adapter.out.internal.TokenCoordinator.TokenIssuer;
import com.kista.tradingcore.broker.domain.model.toss.TossApiException;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;

// Toss 토큰 메모리 캐시 — client_id(appKey) 키. Toss는 같은 client_id로 재발급하면 이전 토큰을 무효화하므로
// 캐시 키도 계좌가 아니라 client_id다(연결 테스트·신규 등록처럼 계좌 id가 없는 발급도 같은 키에 넣는다).
// Toss 호출은 단일 인스턴스 kista-worker(엔진) 프로세스에서만 일어난다는 전제(지침서 05 단계 A) 위에서
// 분산 lease 없이 JVM-local 키별 락으로 동시 발급을 막는다. 재시작하면 비어 있어 첫 호출이 1회 재발급한다.
// web 프로세스가 Toss를 직접 부르면(탈퇴 시 미체결 취소 등) 그쪽 발급이 이 캐시 토큰을 무효화하고,
// 다음 호출의 401 복구가 1회 재발급으로 흡수한다(→ docs/agents/vendors/toss.md "토큰·인증").
@Component
class TossTokenCache {

    private static final Duration TOKEN_EXPIRY_MARGIN = Duration.ofMinutes(5); // OAuth 만료보다 앞당겨 캐시에서 버리는 여유분
    // 방금 발급한 토큰이 리소스 서버에 아직 반영되지 않아 401이 나는 전파 지연 보호 구간 —
    // 이 안에서 같은 토큰이 거절되면 재발급하지 않고 같은 토큰으로 백오프 재시도하게 한다(TossHttpClient 재시도 예산 ~1.8s)
    private static final Duration RECENT_ISSUE_WINDOW = Duration.ofSeconds(2);

    private final ConcurrentMap<String, CachedToken> tokens = new ConcurrentHashMap<>(); // client_id → 현재 토큰
    private final ConcurrentMap<String, ReentrantLock> locks = new ConcurrentHashMap<>(); // client_id별 발급 락
    private final Clock clock; // 현재 시각 기준 — 테스트에서 고정·이동 시계 주입

    TossTokenCache(Clock clock) {
        this.clock = clock;
    }

    // 유효한 캐시 토큰을 반환하고, 없으면 client_id 락 안에서 한 번만 발급한다
    String obtain(String clientId, TokenIssuer issuer) {
        // 1차 조회 — 락 없이 빠른 경로
        CachedToken cached = validToken(clientId);
        if (cached != null) {
            return cached.accessToken();
        }
        return withLock(clientId, () -> {
            // 2차 조회(double-check) — 락을 기다리는 동안 다른 스레드가 이미 발급했을 수 있다
            CachedToken current = validToken(clientId);
            return current != null ? current.accessToken() : issueAndStore(clientId, issuer).accessToken();
        });
    }

    // 401 복구 — 거절된 토큰과 캐시를 비교해 재사용·전파 대기·재발급 중 하나를 고른다.
    // forceReissue=true는 같은 토큰이 이미 전파 대기를 거치고도 다시 거절된 경우(TossHttpClient가 판정)라 재발급을 강제한다
    RecoveredToken recover(String clientId, String rejectedToken, TokenIssuer issuer, boolean forceReissue) {
        return withLock(clientId, () -> {
            CachedToken current = validToken(clientId);
            // 1. 다른 스레드(또는 연결 테스트)가 이미 새 토큰을 넣어 두었다 — 그대로 쓴다(전파 대기 없음, 기존 동작과 같음)
            if (current != null && !current.accessToken().equals(rejectedToken)) {
                return new RecoveredToken(current.accessToken(), false);
            }
            // 2. 거절된 토큰이 방금 발급한 그 토큰 — 전파 지연일 수 있어 재발급 없이 같은 토큰으로 백오프 재시도
            if (current != null && !forceReissue && isRecent(current)) {
                return new RecoveredToken(rejectedToken, true);
            }
            // 3. 그 밖(캐시 없음·만료·보호 구간 지남·강제) — 실제 재발급
            return new RecoveredToken(issueAndStore(clientId, issuer).accessToken(), true);
        });
    }

    // 연결 테스트·등록 검증 — 발급·캐시 저장만 client_id 락 안에서 하고, 검증 호출(계좌 조회)은 락을 푼 뒤 한다.
    // 발급과 저장 사이에 락이 없으면 그 사이 401 복구가 재발급해 방금 받은 검증 토큰을 Toss에서 무효화하고,
    // 검증은 자격 오류로 실패하며 캐시엔 무효 토큰이 '최근 발급'으로 남는다. 발급 중에 들어온 복구는 락이 풀린 뒤
    // 캐시의 검증 토큰을 보고 재발급 없이 그것을 쓴다(recover 1번 경로).
    // 계좌 조회까지 락 안에 두면 같은 키의 배치 401 복구가 외부 호출 두 번(연결 3초·읽기 10초씩, 최악 ~26초) 동안
    // 멈춰 개장 배치 주문이 늦어진다. 락을 푼 뒤의 복구는 1번 경로라 재발급하지 않으므로 검증 토큰도 안전하다
    // (예외: 검증 토큰 자체가 전파 대기 뒤에도 거절된 forceReissue — 그땐 검증도 같은 이유로 실패한다).
    // 배치가 기다리는 시간은 배치 자신의 재발급과 같은 발급 1회로 줄어든다.
    // 만료가 여유분 이하라 캐시할 수 없어도 검증은 계속한다 — 같은 client_id의 이전 토큰은 이미 무효라 캐시에서 뺀다
    <T> T issueForVerification(String clientId, TokenIssuer issuer, Function<String, T> verify) {
        String accessToken = withLock(clientId, () -> {
            IssuedToken issued = issuer.issue();
            if (isCacheable(issued)) {
                put(clientId, issued);
            } else {
                tokens.remove(clientId);
            }
            return issued.accessToken();
        });
        return verify.apply(accessToken);
    }

    private CachedToken issueAndStore(String clientId, TokenIssuer issuer) {
        IssuedToken issued = issuer.issue();
        return put(clientId, issued);
    }

    private CachedToken put(String clientId, IssuedToken issued) {
        // 만료가 여유분보다 짧으면 캐시할 수 없다 — 기존 Redis 구현과 같은 거부
        if (!isCacheable(issued)) {
            throw new TossApiException("Toss token 만료 시간이 5분 이하입니다", null);
        }
        Instant issuedAt = clock.instant();
        Instant expiresAt = issuedAt.plusSeconds(issued.expiresInSeconds()).minus(TOKEN_EXPIRY_MARGIN);
        CachedToken cached = new CachedToken(issued.accessToken(), issuedAt, expiresAt);
        tokens.put(clientId, cached);
        return cached;
    }

    private static boolean isCacheable(IssuedToken issued) {
        return Duration.ofSeconds(issued.expiresInSeconds()).compareTo(TOKEN_EXPIRY_MARGIN) > 0;
    }

    private CachedToken validToken(String clientId) {
        CachedToken cached = tokens.get(clientId);
        return cached != null && clock.instant().isBefore(cached.expiresAt()) ? cached : null;
    }

    private boolean isRecent(CachedToken cached) {
        return clock.instant().isBefore(cached.issuedAt().plus(RECENT_ISSUE_WINDOW));
    }

    private <T> T withLock(String clientId, Supplier<T> body) {
        ReentrantLock lock = locks.computeIfAbsent(clientId, _ -> new ReentrantLock());
        lock.lock();
        try {
            return body.get();
        } finally {
            lock.unlock();
        }
    }

    private record CachedToken(String accessToken, Instant issuedAt, Instant expiresAt) {}
}
