package com.kista.api.benchmark.adapter.out.notify;

import com.kista.api.benchmark.application.event.BenchmarkAlertRaisedEvent;
import com.kista.api.notify.application.port.output.NotifyPort;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

// benchmark가 발행하는 KB Land 수집 알림 이벤트를 받아 관리자 텔레그램(NotifyPort.notifyError)으로 보낸다 — 05 R5에서 notify AlertNotifier를 발행 모듈로 옮겼다.
// HousingBenchmarkService.fetchAndSave()에 @Transactional이 없어 phase 미지정 + fallbackExecution=true로
// 트랜잭션이 있으면 커밋 후, 없으면 즉시 동기 실행되게 한다(notify SchedulerNotifier와 동일 이유).
// FQCN·메서드명이 EPR listener_id라 개명·이동 시 docker-infra.md "배포 직전 EPR 정리 런북" 확인
@Component
@RequiredArgsConstructor
class BenchmarkAlertNotifier {

    private final NotifyPort notifyPort; // 관리자 텔레그램 알림 발송 포트

    @TransactionalEventListener(fallbackExecution = true)
    void onBenchmarkAlertRaised(BenchmarkAlertRaisedEvent event) {
        notifyPort.notifyError(new RuntimeException(event.message()));
    }
}
