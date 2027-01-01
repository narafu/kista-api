package com.kista.api.architecture;

import com.kista.api.ops.application.port.output.AuditLogPort;
import com.kista.api.ops.domain.model.AuditAction;
import com.kista.api.user.application.event.UserSeedPromotedEvent;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.kernel.StrategyType;
import com.kista.shared.platform.telegram.TelegramHttpClient;
import com.kista.tradingcore.privacy.application.event.PrivacyAlertRaisedEvent;
import com.kista.tradingcore.trading.domain.model.CycleRestartPolicy;
import com.kista.tradingcore.trading.application.event.CycleEndedEvent;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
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
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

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
    @MockitoBean TelegramHttpClient telegramHttpClient;
    @MockitoBean AuditLogPort auditLogPort; // UserSeedPromotedAuditListener(durable)의 실패를 만든다
    @MockitoBean TradingUserProfilePort userProfilePort; // 수신자 없음 — CycleEndedNotifier 실행 여부만 본다

    @Test
    void durable_리스너가_실패하면_미완료_행이_남고_재제출로_완료된다() {
        UserSeedPromotedEvent event = new UserSeedPromotedEvent(UUID.randomUUID());
        doThrow(new RuntimeException("강제 실패 1회차")).doNothing()
                .when(auditLogPort).log(any(), eq(AuditAction.USER_ROLE_CHANGE), eq(event.userId()), any());

        // 운영처럼 트랜잭션 안에서 발행 — 커밋 뒤 리스너 예외는 발행자로 올라오지 않는다
        transactionTemplate.executeWithoutResult(_ -> eventPublisher.publishEvent(event));
        assertThat(rows(event.userId().toString())).isEqualTo(1);

        failedEventPublications.resubmit(ResubmissionOptions.defaults().withFilter(pub -> event.equals(pub.getEvent())));

        // completion-mode: delete — 완료된 행은 남지 않는다
        assertThat(rows(event.userId().toString())).isZero();
        verify(auditLogPort, times(2)).log(any(), eq(AuditAction.USER_ROLE_CHANGE), eq(event.userId()), any());
    }

    // 리스너 본문은 끝났는데 커밋이 실패하는 경우 — UserEventResubmitScheduler는 FAILED만 재발행하므로 PROCESSING으로 남으면 재기동까지 멈춘다
    @Test
    void durable_리스너가_커밋_단계에서_실패하면_FAILED로_남고_재제출로_완료된다() {
        UserSeedPromotedEvent event = new UserSeedPromotedEvent(UUID.randomUUID());
        doAnswer(_ -> {
            violateDeferredConstraint();
            return null;
        }).doNothing().when(auditLogPort).log(any(), eq(AuditAction.USER_ROLE_CHANGE), eq(event.userId()), any());

        transactionTemplate.executeWithoutResult(_ -> eventPublisher.publishEvent(event));
        assertThat(statuses(event.userId().toString())).containsExactly("FAILED");

        failedEventPublications.resubmit(ResubmissionOptions.defaults().withFilter(pub -> event.equals(pub.getEvent())));

        assertThat(rows(event.userId().toString())).isZero();
        verify(auditLogPort, times(2)).log(any(), eq(AuditAction.USER_ROLE_CHANGE), eq(event.userId()), any());
    }

    @Test
    void 알림_리스너는_실패해도_행을_남기지_않는다() {
        String marker = "EPR 검증 " + UUID.randomUUID();
        PrivacyAlertRaisedEvent event = new PrivacyAlertRaisedEvent(PrivacyAlertRaisedEvent.Severity.BLOCKING, marker);
        doThrow(new RuntimeException("강제 실패")).when(telegramHttpClient).sendMessage(anyString(), contains(marker), anyString());

        transactionTemplate.executeWithoutResult(_ -> eventPublisher.publishEvent(event));

        verify(telegramHttpClient).sendMessage(anyString(), contains(marker), anyString());
        assertThat(rows(marker)).isZero();
    }

    @Test
    void 트랜잭션_밖에서_발행한_알림은_즉시_실행되고_행을_남기지_않는다() {
        UUID userId = UUID.randomUUID();
        CycleEndedEvent event = new CycleEndedEvent(userId, UUID.randomUUID(), "계좌",
                StrategyType.PRIVACY, StrategyTicker.SOXL, CycleRestartPolicy.STOP);

        eventPublisher.publishEvent(event);

        verify(userProfilePort).findByUserId(userId); // 리스너가 수신자를 조회했다 = 실행됐다
        assertThat(rows(userId.toString())).isZero();
    }

    // 지연 제약은 COMMIT 때 검사된다 — 여기서는 통과하고 리스너 트랜잭션의 커밋이 DB에서 실패한다(임시 테이블은 롤백과 함께 사라진다)
    private void violateDeferredConstraint() {
        jdbcTemplate.execute("CREATE TEMP TABLE epr_commit_failure (id INT UNIQUE DEFERRABLE INITIALLY DEFERRED) ON COMMIT DROP");
        jdbcTemplate.update("INSERT INTO epr_commit_failure VALUES (1), (1)");
    }

    private List<String> statuses(String marker) {
        return jdbcTemplate.queryForList(
                "SELECT status FROM public.event_publication WHERE serialized_event LIKE ?", String.class, "%" + marker + "%");
    }

    // event_publication은 전역 테이블이라 이 테스트가 만든 고유값이 든 행만 센다
    private long rows(String marker) {
        return jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM public.event_publication WHERE serialized_event LIKE ?", Long.class, "%" + marker + "%");
    }
}
