package com.kista.tradingcore.stats.application.service;

import com.kista.shared.platform.cache.TtlResultCache;
import com.kista.tradingcore.trading.application.event.StrategyCapitalChangedEvent;
import com.kista.tradingcore.trading.application.event.TradingReportReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.time.Duration;
import java.util.UUID;
import java.util.function.Supplier;

// 요약·자산 곡선 결과 캐시 — 두 서비스가 한 인스턴스를 나눠 쓰고, 사용자 단위로 함께 비운다.
// 매매 리포트(체결·포지션 스냅샷 저장) 직후엔 onTradingReportReady가, 투자금·시드·VR 재설정·체결 보정·재개·삭제 직후엔 onStrategyCapitalChanged가 사용자 키를 비우고, 그 외 변경은 TTL 만료에 맡긴다
@Component
class StatsResultCache {

    private static final Duration TTL = Duration.ofMinutes(5);

    private final TtlResultCache cache;

    StatsResultCache(Clock clock) {
        this.cache = new TtlResultCache(clock);
    }

    // 사용자 단위 무효화 대상 캐시 키
    interface UserScopedKey {
        UUID userId();
    }

    <V> V getOrCompute(UserScopedKey key, Supplier<V> compute) {
        return cache.getOrCompute(key, TTL, compute);
    }

    // 매매 리포트 발행 = 체결·포지션 스냅샷 저장 완료 — 그 사용자의 summary/equity-curve 캐시만 비운다.
    // 체결 0건이어도 스냅샷이 쌓여 곡선이 바뀌므로 무조건 비운다. 발행처(TradingReporter)가 트랜잭션 밖이라 동기 @EventListener로 충분하고,
    // HIGHEST_PRECEDENCE로 TradingReportNotifier(SSE 발행)보다 먼저 실행해 UI 재조회가 stale 캐시를 받지 않게 한다
    @EventListener
    @Order(Ordered.HIGHEST_PRECEDENCE)
    void onTradingReportReady(TradingReportReadyEvent event) {
        invalidateUser(event.userId());
    }

    // 투자금 추가·인출·시드 수정·VR 재설정·체결 보정·재개·삭제 — 트랜잭션 동기화가 활성이면 커밋 뒤(afterCommit)에, 아니면 즉시 그 사용자 캐시를 비운다.
    // 삭제(StrategyService.delete)는 NOT_SUPPORTED지만 동기화는 활성(SYNCHRONIZE_ALWAYS)이라 무효화가 메서드 스코프 종료 시점에 실행된다.
    // @TransactionalEventListener는 모듈리스 event_publication 행을 남겨 메모리 캐시 무효화엔 과하므로 @EventListener + 동기화 콜백을 쓴다
    @EventListener
    void onStrategyCapitalChanged(StrategyCapitalChangedEvent event) {
        UUID userId = event.userId();
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    invalidateUser(userId);
                }
            });
        } else {
            invalidateUser(userId);
        }
    }

    private void invalidateUser(UUID userId) {
        cache.invalidateIf(key -> key instanceof UserScopedKey k && k.userId().equals(userId));
    }
}
