package com.kista.api.market.adapter.out.notify;

import com.kista.api.market.application.event.FearGreedFetchFailedEvent;
import com.kista.api.notify.application.port.output.NotifyPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

// market이 발행하는 공포탐욕 수집 실패 이벤트를 받아 관리자 텔레그램(NotifyPort.notifyError)으로 보낸다 — 05 R5에서 notify AlertNotifier를 발행 모듈로 옮겼다.
// FearGreedService.fetchAndSave()에 @Transactional이 없어 phase 미지정 + fallbackExecution=true로
// 트랜잭션이 있으면 커밋 후, 없으면 즉시 동기 실행되게 한다(notify SchedulerNotifier와 동일 이유).
// FQCN·메서드명이 EPR listener_id라 개명·이동 시 docker-infra.md "배포 직전 EPR 정리 런북" 확인
@Component
@RequiredArgsConstructor
class FearGreedAlertNotifier {

    private final NotifyPort notifyPort; // 관리자 텔레그램 알림 발송 포트

    @TransactionalEventListener(fallbackExecution = true)
    void onFearGreedFetchFailed(FearGreedFetchFailedEvent event) {
        notifyPort.notifyError(new RuntimeException(event.message()));
    }
}
