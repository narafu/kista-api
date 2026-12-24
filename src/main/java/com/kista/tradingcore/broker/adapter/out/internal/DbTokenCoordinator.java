package com.kista.tradingcore.broker.adapter.out.internal;

import com.kista.tradingcore.broker.adapter.out.persistence.BrokerTokenStore;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;

// account_id 키 broker_tokens 캐시 — 재발급이 이전 토큰을 무효화하지 않는 브로커(메리츠 등) 공용.
// JVM-local 더블체크락 + PostgreSQL broker_tokens 캐시. Toss(TossTokenCache, client_id 키 메모리 캐시)와 메커니즘이 다르다 —
// 재발급이 비파괴적이라 계좌 키로 두고 재시작 뒤에도 DB에서 이어 쓴다. 메리츠도 메모리로 옮기려면 연속 발급이 같은 토큰을
// 돌려주는지 실계좌 재확인이 먼저다(docs/agents/vendors/meritz.md, docs/agents/modules/tradingcore/broker.md adapter/out/internal 항목).
@Component
public class DbTokenCoordinator {

    // 계좌별 락 — 같은 계좌 동시 호출이 토큰을 N번 발급하는 것 방지
    private final ConcurrentMap<UUID, ReentrantLock> locks = new ConcurrentHashMap<>();
    private final BrokerTokenStore tokenStore;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    public DbTokenCoordinator(BrokerTokenStore tokenStore, Clock clock) {
        this.tokenStore = tokenStore;
        this.clock = clock;
    }

    // 정상 조회 — 캐시 히트 시 즉시 반환, 미스 시 issuer로 신규 발급 후 캐시에 저장
    public String obtain(UUID accountId, Supplier<IssuedToken> issuer) {
        // 1차 조회 — 락 없이 빠른 경로
        return tokenStore.findValidToken(accountId, threshold())
                .orElseGet(() -> obtainLocked(accountId, issuer));
    }

    private String obtainLocked(UUID accountId, Supplier<IssuedToken> issuer) {
        ReentrantLock lock = locks.computeIfAbsent(accountId, _ -> new ReentrantLock());
        lock.lock();
        try {
            // 2차 조회(double-check) — 다른 스레드가 이미 발급했을 수 있음
            return tokenStore.findValidToken(accountId, threshold())
                    .orElseGet(() -> issueAndCache(accountId, issuer));
        } finally {
            lock.unlock();
        }
    }

    // 401 복구 — rejectedToken을 무효화하고 최신/신규 토큰을 반환한다
    public RecoveredToken recover(UUID accountId, String rejectedToken, Supplier<IssuedToken> issuer) {
        // accountId+rejectedToken 정확 일치 시만 무효화 — 이미 다른 스레드가 재발급했다면 no-op
        tokenStore.invalidateToken(accountId, rejectedToken, OffsetDateTime.now(clock).minusHours(1));
        // 무효화로 캐시가 miss 상태가 되어 obtain이 신규 발급 경로로 재진입한다.
        // 재발급이 파괴적이지 않아 재사용 여부를 판별할 필요가 없어 항상 freshlyIssued=true로 보고한다.
        return new RecoveredToken(obtain(accountId, issuer), true);
    }

    private String issueAndCache(UUID accountId, Supplier<IssuedToken> issuer) {
        IssuedToken issued = issuer.get();
        // 남은 유효 시간이 없다(만료 정보 없음·이미 지난 만료) — 저장해도 다음 조회에서 버려지므로 캐시하지 않고 이번 호출에만 쓴다
        if (issued.expiresInSeconds() <= 0) {
            return issued.accessToken();
        }
        OffsetDateTime expiresAt = OffsetDateTime.now(clock).plusSeconds(issued.expiresInSeconds());
        tokenStore.saveToken(accountId, issued.accessToken(), expiresAt);
        return issued.accessToken();
    }

    // 만료 1분 전부터 무효 처리 — 경계값 만료 오류(EGW00123) 방지
    private OffsetDateTime threshold() {
        return OffsetDateTime.now(clock).plusMinutes(1);
    }
}
