package com.kista.api.notify.adapter.in.event;

import com.kista.api.notify.adapter.out.sse.TradeSseEmitterRegistry;
import com.kista.api.user.application.event.UserSessionsEndedEvent;
import lombok.RequiredArgsConstructor;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

// 세션이 끝난 사용자의 체결 스트림을 닫는다. 스트림은 이 프로세스(kista-web) 메모리에 있고 발행 지점도 모두 kista-web이다.
// @TransactionalEventListener는 event_publication 행을 남기는데, 놓쳐도 5분 안에 끊기고 재발행하는 worker에는 스트림이 없어
// @EventListener + 동기화 콜백을 쓴다(TradingStatsService 캐시 무효화와 같은 방식)
@Component
@RequiredArgsConstructor
class UserSessionsEndedListener {

    private final TradeSseEmitterRegistry tradeSseEmitterRegistry;

    @EventListener
    void on(UserSessionsEndedEvent event) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            tradeSseEmitterRegistry.closeAll(event.userId());
            return;
        }
        // 커밋 전에 닫으면 화면이 아직 유효한 세션으로 다시 붙을 수 있다
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                tradeSseEmitterRegistry.closeAll(event.userId());
            }
        });
    }
}
