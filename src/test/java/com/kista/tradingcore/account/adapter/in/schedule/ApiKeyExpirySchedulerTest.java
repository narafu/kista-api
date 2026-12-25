package com.kista.tradingcore.account.adapter.in.schedule;

import static org.mockito.Mockito.doAnswer;
import com.kista.shared.platform.scheduling.SchedulerLockService.LockedTask;
import java.util.Optional;
import com.kista.shared.kernel.Broker;
import com.kista.shared.platform.scheduling.SchedulerLockService;
import com.kista.tradingcore.account.application.event.ApiKeyExpiringEvent;
import com.kista.tradingcore.account.application.port.output.AccountPort;
import com.kista.tradingcore.account.domain.model.Account;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.ApplicationEventPublisher;

import com.kista.shared.platform.time.TimeZones;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static com.kista.tradingcore.support.TradingFixtures.anAccount;

class ApiKeyExpirySchedulerTest {

    AccountPort accountPort = mock(AccountPort.class);
    ApplicationEventPublisher publisher = mock(ApplicationEventPublisher.class);
    SchedulerLockService lock = mock(SchedulerLockService.class);
    // 2026-10-18 10:00 KST
    Instant now = Instant.parse("2026-10-18T01:00:00Z");
    ApiKeyExpiryScheduler scheduler = new ApiKeyExpiryScheduler(accountPort, publisher, lock, Clock.fixed(now, TimeZones.KST));

    private Account account(Instant expiresAt) {
        return anAccount()
                .nickname("메리츠")
                .accountNo("n")
                .appKey("a")
                .secretKey("s")
                .broker(Broker.MERITZ)
                .createdAt(now)
                .apiKeyExpiresAt(expiresAt)
                .build();
    }

    @Test
    void publishesOnlyAt30_7_0DaysLeft() {
        when(accountPort.findAll()).thenReturn(List.of(
                account(now.plus(Duration.ofDays(30))), account(now.plus(Duration.ofDays(7))), account(now),
                account(now.plus(Duration.ofDays(8))), account(null)));

        scheduler.publishDue(null);

        ArgumentCaptor<ApiKeyExpiringEvent> ev = ArgumentCaptor.forClass(ApiKeyExpiringEvent.class);
        verify(publisher, times(3)).publishEvent(ev.capture());
        assertThat(ev.getAllValues()).extracting(ApiKeyExpiringEvent::daysLeft).containsExactly(30, 7, 0);
    }

    @Test
    void 한_계좌의_알림_실패가_다음_계좌를_막지_않는다() {
        when(accountPort.findAll()).thenReturn(List.of(account(now.plus(Duration.ofDays(30))), account(now)));
        doThrow(new IllegalStateException("리스너 실패")).doNothing().when(publisher).publishEvent(any(ApiKeyExpiringEvent.class));

        scheduler.publishDue(null);

        verify(publisher, times(2)).publishEvent(any(ApiKeyExpiringEvent.class));
    }

    @Test
    void expiryDateIsComputedInKst() {
        // 15:30Z = 다음날 00:30 KST → 오늘(10-18 KST) 기준 만료일 10-25 KST, 7일 전
        Instant expiresAt = Instant.parse("2026-10-24T15:30:00Z");
        when(accountPort.findAll()).thenReturn(List.of(account(expiresAt)));

        scheduler.publishDue(null);

        ArgumentCaptor<ApiKeyExpiringEvent> ev = ArgumentCaptor.forClass(ApiKeyExpiringEvent.class);
        verify(publisher).publishEvent(ev.capture());
        assertThat(ev.getValue().daysLeft()).isEqualTo(7);
        assertThat(ev.getValue().expiresOn()).isEqualTo(java.time.LocalDate.of(2026, 10, 25));
    }

    @Test
    void mockAccountIgnored() {
        // 만료일 출처가 없는 MOCK은 값이 있어도 발행 대상에서 제외한다
        Account mockAcc = anAccount()
                .nickname("모의")
                .accountNo("n")
                .appKey("a")
                .secretKey("s")
                .broker(Broker.MOCK)
                .createdAt(now)
                .apiKeyExpiresAt(now)
                .build();
        when(accountPort.findAll()).thenReturn(List.of(mockAcc));

        scheduler.publishDue(null);

        org.mockito.Mockito.verifyNoInteractions(publisher);
    }

    @Test
    void meritzAccountWithExpiryIsPublished() {
        // +1년 만료일(ESTIMATED) 증권사도 점검 대상 — 메리츠·Toss 모두 발행
        Account meritz = anAccount()
                .nickname("메리츠")
                .accountNo("n")
                .appKey("a")
                .secretKey("s")
                .broker(Broker.MERITZ)
                .createdAt(now)
                .apiKeyExpiresAt(now.plus(Duration.ofDays(7)))
                .build();
        Account toss = anAccount()
                .nickname("TOSS")
                .accountNo("n")
                .appKey("a")
                .secretKey("s")
                .createdAt(now)
                .apiKeyExpiresAt(now)
                .build();
        when(accountPort.findAll()).thenReturn(List.of(meritz, toss));

        scheduler.publishDue(null);

        ArgumentCaptor<ApiKeyExpiringEvent> ev = ArgumentCaptor.forClass(ApiKeyExpiringEvent.class);
        verify(publisher, times(2)).publishEvent(ev.capture());
        assertThat(ev.getAllValues()).extracting(ApiKeyExpiringEvent::daysLeft).containsExactly(7, 0);
    }

    @Test
    void lockNameAndDuration() throws Exception {
        scheduler.run();
        verify(lock).tryRun(eq("api-key-expiry"), eq(Duration.ofMinutes(30)), any());
    }

    @Test
    void 점검을_거른_날의_알림_단계는_다음_실행에서_한_번만_보낸다() {
        // 마지막 점검 10-15 → 16·17일을 걸렀다. 지금 29일(그 사이 30일), 6일(그 사이 7일), -1일(그 사이 0일)
        when(lock.lastFinishedAt("api-key-expiry")).thenReturn(Optional.of(Instant.parse("2026-10-15T01:00:00Z")));
        when(accountPort.findAll()).thenReturn(List.of(
                account(now.plus(Duration.ofDays(29))), account(now.plus(Duration.ofDays(6))), account(now.minus(Duration.ofDays(1))),
                account(now.plus(Duration.ofDays(27))), account(now.minus(Duration.ofDays(3)))));

        scheduler.publishDue(scheduler.previousRunDate());

        ArgumentCaptor<ApiKeyExpiringEvent> ev = ArgumentCaptor.forClass(ApiKeyExpiringEvent.class);
        verify(publisher, times(3)).publishEvent(ev.capture());
        assertThat(ev.getAllValues()).extracting(ApiKeyExpiringEvent::daysLeft).containsExactly(29, 6, -1);
    }

    @Test
    void 어제_점검했으면_지난_단계를_다시_보내지_않는다() {
        when(lock.lastFinishedAt("api-key-expiry")).thenReturn(Optional.of(now.minus(Duration.ofDays(1))));
        when(accountPort.findAll()).thenReturn(List.of(
                account(now.plus(Duration.ofDays(29))), account(now.plus(Duration.ofDays(6))), account(now.minus(Duration.ofDays(1)))));

        scheduler.publishDue(scheduler.previousRunDate());

        org.mockito.Mockito.verifyNoInteractions(publisher);
    }

    @Test
    void run은_락을_잡기_전에_마지막_점검일을_읽는다() throws Exception {
        when(lock.lastFinishedAt("api-key-expiry")).thenReturn(Optional.of(now.minus(Duration.ofDays(2))));
        when(accountPort.findAll()).thenReturn(List.of(account(now.plus(Duration.ofDays(6))))); // 어제가 7일 전이었다
        // 실제 락은 획득하는 순간 완료 시각을 지운다
        doAnswer(inv -> {
            when(lock.lastFinishedAt("api-key-expiry")).thenReturn(Optional.empty());
            inv.<LockedTask>getArgument(2).run();
            return true;
        }).when(lock).tryRun(any(), any(), any());

        scheduler.run();

        verify(publisher).publishEvent(any(ApiKeyExpiringEvent.class));
    }
}
