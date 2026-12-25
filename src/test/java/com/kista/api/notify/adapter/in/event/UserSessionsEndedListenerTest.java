package com.kista.api.notify.adapter.in.event;

import com.kista.api.notify.adapter.out.sse.TradeSseEmitterRegistry;
import com.kista.api.user.application.event.UserSessionsEndedEvent;
import org.junit.jupiter.api.Test;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.UUID;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class UserSessionsEndedListenerTest {

    private final TradeSseEmitterRegistry registry = mock(TradeSseEmitterRegistry.class);
    private final UserSessionsEndedListener listener = new UserSessionsEndedListener(registry);
    private final UUID userId = UUID.randomUUID();

    @Test
    void 트랜잭션_안이면_커밋된_뒤에_닫는다() {
        TransactionSynchronizationManager.initSynchronization();
        try {
            listener.on(new UserSessionsEndedEvent(userId));
            verify(registry, never()).closeAll(userId); // 커밋 전 — 롤백되면 닫지 않는다

            TransactionSynchronizationManager.getSynchronizations().forEach(TransactionSynchronization::afterCommit);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
        verify(registry).closeAll(userId);
    }

    @Test
    void 트랜잭션_밖이면_바로_닫는다() {
        listener.on(new UserSessionsEndedEvent(userId));

        verify(registry).closeAll(userId);
    }
}
