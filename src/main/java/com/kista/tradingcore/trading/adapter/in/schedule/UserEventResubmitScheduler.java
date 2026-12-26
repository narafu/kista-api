package com.kista.tradingcore.trading.adapter.in.schedule;

import com.kista.tradingcore.trading.application.port.output.TradingErrorReportPort;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import com.kista.shared.platform.role.ConditionalOnWorkerRole;
import org.springframework.modulith.events.EventPublication;
import org.springframework.modulith.events.FailedEventPublications;
import org.springframework.modulith.events.ResubmissionOptions;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

// 실패해 FAILED로 남은 event_publication을 주기적으로 재발행한다 — Modulith 기본 재발행은 재기동 시 1회뿐이라 이 잡이 유일한 재기동 전 재시도 경로다.
// 행을 남기는 리스너는 @DurableEventListener(다시 실행해도 안전한 cascade·동기화·감사)뿐이라 이벤트 종류를 가리지 않는다.
// 처음 실패를 발견한 회차에만 관리자에게 알린다(completionAttempts는 재발행마다 1씩 늘고 첫 실패 시 1).
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnWorkerRole // web role이면 비활성 — 운영 worker 단일 인스턴스만
class UserEventResubmitScheduler {

    private static final Duration MIN_AGE = Duration.ofMinutes(5); // 상태 NULL 레거시 행만 거른다 — Modulith 2.1.1 SQL은 OR 우선순위상 FAILED 행엔 적용되지 않는다
    private static final int BATCH_SIZE = 10_000; // 한 회차에 읽는 FAILED 행 상한 — 사실상 전부

    private final FailedEventPublications failedEventPublications; // Modulith 실패 publication 재발행 API
    private final TradingErrorReportPort errorReportPort;           // 관리자 알림

    @Scheduled(fixedDelay = 10, initialDelay = 10, timeUnit = TimeUnit.MINUTES)
    void resubmitFailedEvents() {
        failedEventPublications.resubmit(ResubmissionOptions.defaults()
                .withMinAge(MIN_AGE)
                .withBatchSize(BATCH_SIZE)
                .withFilter(this::alertOnFirstFailure));
    }

    // 모든 실패 행을 재발행하되(항상 true), 첫 실패 발견 회차면 관리자 알림도 보낸다
    boolean alertOnFirstFailure(EventPublication publication) {
        if (publication.getCompletionAttempts() <= 1) {
            String event = publication.getEvent().getClass().getSimpleName();
            log.error("이벤트 반영 실패 — 재발행 시작: publicationId={}, event={}", publication.getIdentifier(), event);
            errorReportPort.reportError(new IllegalStateException(
                    "이벤트(" + event + ") 반영 실패 — 10분마다 재발행합니다. publicationId=" + publication.getIdentifier()));
        }
        return true;
    }
}
