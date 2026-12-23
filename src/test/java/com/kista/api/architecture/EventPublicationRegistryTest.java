package com.kista.api.architecture;

import com.kista.shared.platform.telegram.TelegramHttpClient;
import com.kista.tradingcore.privacy.application.event.PrivacyAlertRaisedEvent;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.modulith.events.FailedEventPublications;
import org.springframework.modulith.events.ResubmissionOptions;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

// EPR이 리스너 annotation(@ApplicationModuleListener 아닌 기존 @TransactionalEventListener)과
// 무관하게 전역 추적되는지 실증 — 다음 태스크들의 annotation-미변경 결정의 전제 검증
// 원래 MarketClosedEvent/TradingAlertNotifier.onMarketClosed로 검증했고, 그 뒤 market FearGreedAlertNotifier를 썼다.
// 그 리스너는 스케쥴러 실패 알림과 중복이라 삭제돼(benchmark BenchmarkAlertNotifier와 같은 이유) 같은 패턴의
// privacy PrivacyAlertNotifier.onPrivacyAlert(@TransactionalEventListener(fallbackExecution=true) + notifyError 단일 호출)로
// 이벤트만 교체, 검증 대상(EPR 메커니즘 자체)은 동일. 발송 어댑터가 package-private이라 그 아래 TelegramHttpClient를 목으로 둔다.
// kista.role=web — worker 기동 잡(캘린더 적재·배치 재개)이 테스트에서 Alpaca·텔레그램을 실제로 부르지 않게 한다(EPR 검증엔 worker 빈 불필요)
@SpringBootTest(properties = "kista.role=web")
@ActiveProfiles("test")
@Execution(ExecutionMode.SAME_THREAD)
class EventPublicationRegistryTest {

    @Autowired ApplicationEventPublisher eventPublisher;
    @Autowired FailedEventPublications failedEventPublications;
    @Autowired JdbcTemplate jdbcTemplate;
    @MockitoBean TelegramHttpClient telegramHttpClient;

    @Test
    void 리스너_실패_시_incomplete_publication이_기록되고_재제출로_완료된다() {
        // PrivacyAlertNotifier.onPrivacyAlert(@TransactionalEventListener(fallbackExecution=true))가
        // BLOCKING 경보를 notifyError로 보낸다 — 이 리스너는 어떤 코드도 바꾸지 않은 기존 프로덕션 리스너다
        doThrow(new RuntimeException("강제 실패 1회차"))
                .doNothing()
                .when(telegramHttpClient).sendMessage(anyString(), contains("EPR 검증 알림"), anyString());

        try {
            eventPublisher.publishEvent(new PrivacyAlertRaisedEvent(PrivacyAlertRaisedEvent.Severity.BLOCKING, "EPR 검증 알림"));
        } catch (RuntimeException _) {
            // fallbackExecution 동기 리스너 예외가 발행자까지 전파됨 — 이 테스트에서는 무시
        }

        // event_publication은 전역 테이블이라 다른 @SpringBootTest가 발행한 이벤트도 함께 쌓인다 —
        // event_type으로 이 테스트가 발행한 PrivacyAlertRaisedEvent만 좁혀서 집계(전체 COUNT는 병렬/타 테스트 오염에 취약)
        Long incompleteCount = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM event_publication WHERE event_type LIKE '%PrivacyAlertRaisedEvent' AND completion_date IS NULL", Long.class);
        assertThat(incompleteCount).isEqualTo(1L);

        failedEventPublications.resubmit(ResubmissionOptions.defaults()); // Modulith 2.2에서 IncompleteEventPublications 폐기 — 기본 옵션은 최소 경과 시간 0

        Long remainingIncomplete = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM event_publication WHERE event_type LIKE '%PrivacyAlertRaisedEvent' AND completion_date IS NULL", Long.class);
        assertThat(remainingIncomplete).isEqualTo(0L);
        // completion-mode: delete — 완료된 행은 남지 않는다
        Long remainingAll = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM event_publication WHERE event_type LIKE '%PrivacyAlertRaisedEvent'", Long.class);
        assertThat(remainingAll).isEqualTo(0L);
        verify(telegramHttpClient, times(2)).sendMessage(anyString(), contains("EPR 검증 알림"), anyString()); // 최초 실패 1회 + 재제출 성공 1회
    }
}
