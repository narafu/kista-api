package com.kista.api.architecture;

import com.kista.api.user.domain.model.AdminNotificationSettings;
import com.kista.api.user.application.port.output.AdminNotificationSettingsPort;
import com.kista.api.ops.adapter.out.persistence.audit.AuditLogStore;
import com.kista.api.user.application.event.UserSeedPromotedEvent;
import com.kista.api.user.application.port.output.UserPort;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import org.springframework.modulith.events.core.Staleness;
import org.springframework.modulith.events.core.EventPublicationRegistry;
import java.util.stream.Stream;
import java.util.UUID;
import java.util.List;
import com.kista.shared.kernel.UserDeletedEvent;
import com.kista.shared.platform.scheduling.SchedulerLifecycleEvent;
import com.kista.shared.platform.telegram.TelegramHttpClient;
import com.kista.tradingcore.privacy.application.event.PrivacyAlertRaisedEvent;
import com.kista.tradingcore.trading.domain.model.CycleRestartPolicy;
import com.kista.tradingcore.trading.application.event.CycleCompletedEvent;
import com.kista.tradingcore.trading.application.event.MarketOpenEvent;
import com.kista.tradingcore.trading.application.event.TradingErrorEvent;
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
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionTemplate;


import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

// EPR(event_publication)에 행을 남기는 리스너와 남기지 않는 리스너의 실제 동작을 고정한다.
// @DurableEventListener는 실패하면 미완료 행이 남아 재제출로 완료되고, 알림 리스너는 실패해도 행이 없어 재기동 때 옛 알림이 다시 가지 않는다.
// kista.role=web — worker 기동 잡(캘린더 적재·배치 재개)이 테스트에서 Alpaca·텔레그램을 실제로 부르지 않게 한다(EPR 검증엔 worker 빈 불필요)
@SpringBootTest(properties = "kista.role=web")
@ActiveProfiles("test")
@Execution(ExecutionMode.SAME_THREAD)
class EventPublicationRegistryTest {

    @Autowired ApplicationEventPublisher eventPublisher;
    @Autowired FailedEventPublications failedEventPublications;
    @Autowired JdbcTemplate jdbcTemplate;
    @Autowired TransactionTemplate transactionTemplate;
    @MockitoSpyBean EventPublicationRegistry eventPublicationRegistry;
    @Autowired Staleness staleness; // spring.modulith.events.staleness 설정값
    @MockitoBean TelegramHttpClient telegramHttpClient;
    @MockitoBean AuditLogStore auditLogStore; // UserSeedPromotedAuditListener(durable)의 실패를 만든다
    @MockitoBean AdminNotificationSettingsPort adminNotificationSettingsPort; // 관리자 알림을 받을 사람
    @MockitoBean UserPort userPort; // 수신자 없음 — 알림 리스너가 발송 요청까지 갔는지만 본다

    @Test
    void durable_리스너가_실패하면_미완료_행이_남고_재제출로_완료된다() {
        UserSeedPromotedEvent event = new UserSeedPromotedEvent(UUID.randomUUID());
        doThrow(new RuntimeException("강제 실패 1회차")).doNothing()
                .when(auditLogStore).log(any(), any(), eq(event.userId()), any());

        // 운영처럼 트랜잭션 안에서 발행 — 커밋 뒤 리스너 예외는 발행자로 올라오지 않는다
        transactionTemplate.executeWithoutResult(_ -> eventPublisher.publishEvent(event));
        assertThat(rows(event.userId().toString())).isEqualTo(1);

        failedEventPublications.resubmit(ResubmissionOptions.defaults().withFilter(pub -> event.equals(pub.getEvent())));

        // completion-mode: delete — 완료된 행은 남지 않는다
        assertThat(rows(event.userId().toString())).isZero();
        verify(auditLogStore, times(2)).log(any(), any(), eq(event.userId()), any());
    }

    @Test
    void 알림_리스너는_실패해도_행을_남기지_않는다() {
        String marker = "EPR 검증 " + UUID.randomUUID();
        PrivacyAlertRaisedEvent event = new PrivacyAlertRaisedEvent(PrivacyAlertRaisedEvent.Severity.BLOCKING, marker);
        when(adminNotificationSettingsPort.findActiveAdmins())
                .thenReturn(List.of(AdminNotificationSettings.defaultFor(UUID.randomUUID()).withTelegram("token", "chat", "bot")));
        doThrow(new RuntimeException("강제 실패")).when(telegramHttpClient).sendMessage(any(), anyString(), contains(marker), anyString());

        transactionTemplate.executeWithoutResult(_ -> eventPublisher.publishEvent(event));

        verify(telegramHttpClient).sendMessage(any(), anyString(), contains(marker), anyString());
        assertThat(rows(marker)).isZero();
    }

    // DB가 멈추면 이벤트 저장이 실패한다 — 관리자 오류 알림이 저장을 거치면 가장 필요할 때 나가지 않는다
    @Test
    void 이벤트_저장이_실패해도_관리자_오류_알림은_나간다() {
        String marker = "DB 장애 " + UUID.randomUUID();
        when(adminNotificationSettingsPort.findActiveAdmins())
                .thenReturn(List.of(AdminNotificationSettings.defaultFor(UUID.randomUUID()).withTelegram("token", "chat", "bot")));
        doThrow(new RuntimeException("DB down")).when(eventPublicationRegistry).store(any(), any());

        eventPublisher.publishEvent(SchedulerLifecycleEvent.failed("마감 매매 스케쥴러", new RuntimeException(marker + " 배치")));
        eventPublisher.publishEvent(new TradingErrorEvent(marker + " 전략"));

        verify(telegramHttpClient).sendMessage(any(), anyString(), contains(marker + " 배치"), anyString());
        verify(telegramHttpClient).sendMessage(any(), anyString(), contains(marker + " 전략"), anyString());
    }

    @Test
    void 트랜잭션_밖에서_발행한_알림은_즉시_실행되고_행을_남기지_않는다() {
        UUID userId = UUID.randomUUID();
        CycleCompletedEvent event = new CycleCompletedEvent(userId, UUID.randomUUID(), "계좌",
                StrategyType.PRIVACY, StrategyTicker.SOXL, CycleRestartPolicy.STOP, false);

        eventPublisher.publishEvent(event);

        verify(userPort).findById(userId); // 리스너가 수신자를 조회했다 = 실행됐다
        assertThat(rows(userId.toString())).isZero();
    }

    // 발송 통로가 수신자 조회 실패를 삼키지 않으면 트랜잭션 밖 발행자(매매 배치)로 예외가 올라온다
    @Test
    void 수신자_조회가_실패해도_발행자에게_예외가_번지지_않는다() {
        UUID userId = UUID.randomUUID();
        when(userPort.findById(userId)).thenThrow(new RuntimeException("강제 실패"));

        assertThatCode(() -> eventPublisher.publishEvent(new MarketOpenEvent(userId))).doesNotThrowAnyException();

        verify(userPort).findById(userId);
        assertThat(rows(userId.toString())).isZero();
    }

    // 관리자 수동 체결 보정의 발행 모양 — 롤백된 보정은 알리지 않고, 커밋된 보정은 한 번만 알린다
    @Test
    void 트랜잭션_안에서_발행한_사이클_종료_알림은_커밋_뒤_한_번만_실행된다() {
        UUID userId = UUID.randomUUID();
        CycleCompletedEvent event = new CycleCompletedEvent(userId, UUID.randomUUID(), "계좌",
                StrategyType.PRIVACY, StrategyTicker.SOXL, CycleRestartPolicy.STOP, true);

        transactionTemplate.executeWithoutResult(status -> {
            eventPublisher.publishEvent(event);
            status.setRollbackOnly();
        });
        verify(userPort, never()).findById(userId);

        transactionTemplate.executeWithoutResult(_ -> {
            eventPublisher.publishEvent(event);
            verify(userPort, never()).findById(userId); // 커밋 전에는 실행되지 않는다
        });
        verify(userPort).findById(userId);
    }

    // event_publication은 전역 테이블이라 이 테스트가 만든 고유값이 든 행만 센다
    private long rows(String marker) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM public.event_publication WHERE serialized_event LIKE ?", Long.class, "%" + marker + "%");
    }

    @Test
    void 처리하다_멈춘_이벤트는_오래되면_실패로_바뀌어_재발행_대상이_된다() {
        // 프로세스가 리스너 실행 중 죽으면 FAILED가 되지 못하고 PUBLISHED·PROCESSING·RESUBMITTED로 남는다
        List<UUID> stuck = Stream.of("PUBLISHED", "PROCESSING", "RESUBMITTED").map(status -> insertPublication(status, "2 hours")).toList();
        UUID running = insertPublication("PROCESSING", "1 minute"); // 방금 시작한 처리는 건드리지 않는다
        try {
            eventPublicationRegistry.markStalePublicationsFailed(staleness);

            assertThat(stuck).allSatisfy(id -> assertThat(statusOf(id)).isEqualTo("FAILED"));
            assertThat(statusOf(running)).isEqualTo("PROCESSING");
        } finally {
            Stream.concat(stuck.stream(), Stream.of(running))
                    .forEach(id -> jdbcTemplate.update("DELETE FROM event_publication WHERE id = ?", id));
        }
    }

    private UUID insertPublication(String status, String age) {
        UUID id = UUID.randomUUID();
        jdbcTemplate.update("INSERT INTO event_publication (id, event_type, listener_id, publication_date, serialized_event, status, completion_attempts) "
                        + "VALUES (?, ?, 'stale-test', now() - CAST(? AS interval), ?, ?, 1)",
                id, UserDeletedEvent.class.getName(), age, "{\"userId\":\"" + id + "\"}", status);
        return id;
    }

    private String statusOf(UUID id) {
        return jdbcTemplate.queryForObject("SELECT status FROM event_publication WHERE id = ?", String.class, id);
    }
}
