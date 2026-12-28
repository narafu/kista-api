package com.kista.tradingcore.broker.adapter.out.meritz;

import com.kista.tradingcore.broker.adapter.out.internal.IssuedToken;
import com.kista.tradingcore.broker.adapter.out.internal.RecoveredToken;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

// 메리츠 토큰 메모리 캐시 — appKey 키. 메리츠는 같은 앱키로 다시 발급하면 같은 토큰·같은 expires_date를 돌려주고
// 이전 토큰을 끊지 않는다(2026-12-29 실계좌 연속 발급 2회 확인, 04 D-2). 그래서 저장소 없이 JVM마다 따로 들고 있어도
// worker·web이 서로의 토큰을 무효화하지 않고, 재시작하면 앱키마다 첫 호출이 1회 발급한다.
// 토스(TossTokenCache)와 달리 재발급 직후 전파 대기 구간·강제 재발급·검증 토큰 보호가 없다 — 재발급이 비파괴적이라 필요 없다.
// 항목은 시크릿 지문을 함께 가져, 같은 앱키에 시크릿만 바뀌면(키 교체) 캐시 미스로 보고 새 시크릿으로 발급한다.
// 계좌 키 교체·삭제·탈퇴로 더는 쓰지 않는 앱키 항목은 만료 뒤에도 재시작까지 남는다(앱키당 한 줄이라 지우지 않는다).
@Component
class MeritzTokenCache {

    private static final Duration REFRESH_MARGIN = Duration.ofMinutes(1); // 만료 1분 전부터 재발급 — 경계값 만료 오류(EGW00123) 방지

    private final ConcurrentMap<String, CachedToken> tokens = new ConcurrentHashMap<>(); // appKey → 현재 토큰
    private final ConcurrentMap<String, ReentrantLock> locks = new ConcurrentHashMap<>(); // appKey별 발급 락
    private final Clock clock; // 현재 시각 기준 — 테스트에서 고정·이동 시계 주입

    MeritzTokenCache(Clock clock) {
        this.clock = clock;
    }

    // 유효한 캐시 토큰을 반환하고, 없으면 appKey 락 안에서 한 번만 발급한다
    String obtain(String appKey, String secretKey, Supplier<IssuedToken> issuer) {
        String secret = fingerprint(secretKey);
        CachedToken cached = validToken(appKey, secret); // 1차 조회 — 락 없이 빠른 경로
        if (cached != null) {
            return cached.accessToken();
        }
        return withLock(appKey, () -> {
            CachedToken current = validToken(appKey, secret); // 2차 조회 — 락을 기다리는 동안 다른 스레드가 발급했을 수 있다
            return current != null ? current.accessToken() : issueAndStore(appKey, secret, issuer);
        });
    }

    // 토큰 거절(EGW00121·EGW00123) 복구 — 캐시 토큰이 거절된 토큰과 다르면 다른 스레드가 이미 새로 받은 것이라 그대로 쓰고,
    // 같거나 캐시가 비었으면 재발급한다. 같은 토큰을 동시에 거절당한 스레드들은 첫 스레드가 받은 새 토큰을 나눠 쓴다.
    // 한계: 만료 전 토큰이 거절되면 메리츠 재발급이 같은 문자열을 돌려줘 구분되지 않는다 — 줄 선 스레드마다 다시 발급하고
    // 재시도도 같은 토큰이라 다시 거절된다. 옛 DB 구현(정확 일치 무효화)도 같았다
    RecoveredToken recover(String appKey, String secretKey, String rejectedToken, Supplier<IssuedToken> issuer) {
        String secret = fingerprint(secretKey);
        return withLock(appKey, () -> {
            CachedToken current = validToken(appKey, secret);
            if (current != null && !current.accessToken().equals(rejectedToken)) {
                return new RecoveredToken(current.accessToken(), false);
            }
            return new RecoveredToken(issueAndStore(appKey, secret, issuer), true);
        });
    }

    // 남은 시간이 없는 토큰(만료 정보 없음 0초·이미 지난 만료)은 이번 호출에만 쓰고 캐시하지 않는다.
    // 그때 이전 항목(거절된 토큰일 수 있다)도 빼서 다음 호출이 다시 발급하게 한다
    private String issueAndStore(String appKey, String secret, Supplier<IssuedToken> issuer) {
        IssuedToken issued = issuer.get();
        if (issued.expiresInSeconds() <= 0) {
            tokens.remove(appKey);
        } else {
            Instant expiresAt = clock.instant().plusSeconds(issued.expiresInSeconds());
            tokens.put(appKey, new CachedToken(issued.accessToken(), secret, expiresAt));
        }
        return issued.accessToken();
    }

    private CachedToken validToken(String appKey, String secret) {
        CachedToken cached = tokens.get(appKey);
        if (cached == null || !cached.secret().equals(secret)) return null;
        return clock.instant().plus(REFRESH_MARGIN).isBefore(cached.expiresAt()) ? cached : null;
    }

    private <T> T withLock(String appKey, Supplier<T> body) {
        ReentrantLock lock = locks.computeIfAbsent(appKey, _ -> new ReentrantLock());
        lock.lock();
        try {
            return body.get();
        } finally {
            lock.unlock();
        }
    }

    // 시크릿 원문을 오래 들고 있지 않도록 SHA-256 지문만 둔다
    private static String fingerprint(String secretKey) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(String.valueOf(secretKey).getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 미지원", e);
        }
    }

    private record CachedToken(String accessToken, String secret, Instant expiresAt) {}
}
