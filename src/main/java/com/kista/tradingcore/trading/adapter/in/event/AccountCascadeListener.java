package com.kista.tradingcore.trading.adapter.in.event;

import com.kista.tradingcore.account.application.event.AccountDeletedEvent;
import com.kista.tradingcore.trading.application.event.StrategyCapitalChangedEvent;
import com.kista.tradingcore.trading.application.port.output.StrategyPort;
import lombok.RequiredArgsConstructor;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

// 계좌 삭제 cascade — 계좌의 전략(루트)만 soft-delete. 사이클·포지션·버전은 전략을 따라 보이지 않게 된다.
// AccountService가 직접 포트를 호출하던 것을 이벤트 구독으로 전환(account↔strategy-config 순환 해소).
// AFTER_COMMIT 시점엔 원본 트랜잭션이 종료돼 있으므로, @Modifying soft-delete 쿼리를 위해
// REQUIRES_NEW로 새 트랜잭션을 연다.
@Component
@RequiredArgsConstructor
public class AccountCascadeListener {

    private final StrategyPort strategyPort;
    private final ApplicationEventPublisher eventPublisher; // stats 캐시 무효화 이벤트 발행

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void onAccountDeleted(AccountDeletedEvent event) {
        // 이미 지운 전략은 건너뛰어 멱등(deleted_at IS NULL 조건)
        strategyPort.deleteByAccountId(event.accountId());
        // 삭제된 계좌의 전략이 stats 캐시에 남지 않도록 무효화
        eventPublisher.publishEvent(new StrategyCapitalChangedEvent(event.userId()));
    }
}
