package com.kista.tradingcore.trading.adapter.in.schedule;

import com.kista.shared.platform.scheduling.SchedulerJobRunner;
import com.kista.shared.platform.scheduling.SchedulerLockService;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.domain.model.MarketSessionTimes;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import com.kista.tradingcore.trading.domain.model.BatchContext;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.TradingUserProfile;
import com.kista.tradingcore.trading.domain.model.TradingBatchJob;
import com.kista.tradingcore.trading.domain.model.TradingBatchPhase;
import com.kista.tradingcore.trading.application.service.TradingExecutionFacade;
import com.kista.tradingcore.trading.application.port.output.*;
import com.kista.tradingcore.trading.application.port.output.HeartbeatPort;
import com.kista.shared.platform.scheduling.SchedulerLifecycleEvent;
import com.kista.tradingcore.support.TradingFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.stubbing.Answer;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.support.CronExpression;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;
import static org.mockito.ArgumentMatchers.anyList;
import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import com.kista.shared.kernel.StrategyType;

@ExtendWith(MockitoExtension.class)
class TradingOpenSchedulerTest {

    @Mock TradingExecutionFacade useCase;
    @Mock StrategyPort strategyPort;
    @Mock TradingUserProfilePort userProfilePort;
    @Mock SchedulerLockService schedulerLockService;
    @Mock BatchContextFactory contextFactory;
    @Mock ApplicationEventPublisher events;
    @Mock HeartbeatPort heartbeatPort;
    @Mock TradingCloseScheduler closeScheduler;
    @Mock MarketCalendarPort calendar;
    @Mock TradingErrorReportPort errors;
    @Mock TradingBatchRunPort batchRunPort;

    TradingOpenScheduler scheduler;
    Boolean lockedJobResult; // 락 서비스에 돌려준 성공 여부 — 실행되지 않았으면 null

    private static final UUID USER_ID    = UUID.randomUUID();
    private static final List<UUID> ACTIVE_USER_IDS = List.of(USER_ID); // 활성 사용자 id — 전략 조회에 그대로 전달돼야 한다
    private static final UUID ACCOUNT_ID = UUID.randomUUID();

    private TradingAccount mockAccount(UUID accountId) {
        return TradingFixtures.tradingAccount(accountId, USER_ID);
    }

    private Strategy mockStrategy(UUID accountId, StrategyType type) {
        return aStrategy().accountId(accountId).type(type).build();
    }

    private StrategyCycle mockCycle(UUID strategyId) {
        return aStrategyCycle()
                .strategyId(strategyId)
                .startAmount(new BigDecimal("1000.00"))
                .startDate(LocalDate.now())
                .createdAt(Instant.now())
                .build();
    }

    private TradingUserProfile mockUser() {
        return TradingFixtures.tradingUserProfile(USER_ID);
    }

    @BeforeEach
    void setUp() throws InterruptedException {
        // SchedulerJobRunner는 실제 인스턴스로 생성 — 실행 골격(인터럽트/예외 처리)까지 검증
        SchedulerJobRunner jobRunner = new SchedulerJobRunner(events);
        Clock clock = Clock.fixed(Instant.parse("2026-10-05T13:00:00Z"), TimeZones.KST);
        lenient().when(userProfilePort.findActiveUserIds()).thenReturn(ACTIVE_USER_IDS);
        scheduler = new TradingOpenScheduler(useCase, strategyPort, userProfilePort, schedulerLockService,
                contextFactory, jobRunner, heartbeatPort, closeScheduler,
                new TradingBatchSerialExecutor(), clock, calendar, errors, batchRunPort);
        lenient().when(calendar.findSession(any())).thenReturn(Optional.of(new MarketSessionTimes(
                Instant.parse("2026-10-05T13:30:00Z"), Instant.parse("2026-10-05T20:00:00Z"))));

        // 락을 얻은 것으로 보고 작업을 바로 실행 — 돌려준 성공 여부는 lockedJobResult에 남긴다(false면 락이 풀린다)
        Answer<Boolean> runJob = invocation -> {
            SchedulerLockService.LockedJob job = invocation.getArgument(2);
            try {
                lockedJobResult = job.run();
                return true;
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw e;
            }
        };
        lenient().doAnswer(runJob).when(schedulerLockService).tryRunJob(any(), any(), any());
        lenient().doAnswer(runJob).when(schedulerLockService).takeOverJob(any(), any(), any());
    }

    @Test
    void run_holiday_skipsBatchWithoutHeartbeat() throws InterruptedException {
        // 22:00 핑은 healthchecks.io 개장 슬롯(22:30) 전이라 세지 않는다 — 휴장일 핑은 22:35 슬롯 핑, 마감은 04:30 슬롯 핑이 맡는다
        when(calendar.findSession(any())).thenReturn(Optional.empty());

        scheduler.run();

        verifyNoInteractions(heartbeatPort);
        verifyNoInteractions(useCase);
    }

    // 22:35 하트비트 슬롯 — setUp의 clock은 KST 2026-10-05(월), 다음 거래일은 10-06

    @Test
    void heartbeatSlot_holidayWithoutSession_pingsOpen() {
        when(calendar.findSession(LocalDate.of(2026, 10, 6))).thenReturn(Optional.empty());

        scheduler.pingHeartbeatSlot();

        verify(heartbeatPort).pingOpen();
        verify(heartbeatPort, never()).pingClose();
    }

    @Test
    void heartbeatSlot_tradingDayBatchStillPending_doesNotPing() {
        // 개장을 기다리는 배치는 완료 핑이 대신 간다 — 실패한 배치를 슬롯 핑이 덮으면 안 된다
        when(batchRunPort.findPhase(TradingBatchJob.OPEN, LocalDate.of(2026, 10, 6))).thenReturn(Optional.of(TradingBatchPhase.STARTED));

        scheduler.pingHeartbeatSlot();

        verifyNoInteractions(heartbeatPort);
    }

    @Test
    void heartbeatSlot_tradingDayBatchDoneEarly_pingsOpen() {
        // 대상 전략 없음 등으로 개장 대기 전 조기 반환한 배치는 22:00대에 핑해 슬롯(22:30) 몫으로 세지 않는다 — 슬롯 뒤에 다시 핑
        when(batchRunPort.findPhase(TradingBatchJob.OPEN, LocalDate.of(2026, 10, 6))).thenReturn(Optional.of(TradingBatchPhase.DONE));

        scheduler.pingHeartbeatSlot();

        verify(heartbeatPort).pingOpen();
    }

    @Test
    void heartbeatSlot_calendarNotLoaded_doesNotPingOrThrow() {
        doThrow(new IllegalStateException("시장 세션 미적재")).when(calendar).findSession(any());

        scheduler.pingHeartbeatSlot();

        verifyNoInteractions(heartbeatPort);
    }

    @Test
    void heartbeatSlotCron_firesAfterHealthchecksOpenSlot() {
        // healthchecks.io 개장 체크 cron "30 22 * * 1-5"(Asia/Seoul) — 슬롯 전 핑은 그날 몫으로 세지 않는다
        ZonedDateTime holidayEve = ZonedDateTime.of(2026, 12, 25, 21, 0, 0, 0, TimeZones.KST); // 금 — 미국 성탄절 휴장 세션이 열렸을 KST 저녁
        ZonedDateTime fire = CronExpression.parse(TradingOpenScheduler.HEARTBEAT_SLOT_CRON).next(holidayEve);
        ZonedDateTime healthchecksSlot = CronExpression.parse("0 30 22 * * MON-FRI").next(holidayEve);

        assertThat(fire).isAfter(healthchecksSlot);
        assertThat(fire).isBefore(healthchecksSlot.plusHours(2)); // grace 2h 안
    }

    @Test
    void run_includesBothInfiniteAndPrivacyStrategies() throws InterruptedException {
        // INFINITE + PRIVACY 모두 포함 — 장 개시 스케쥴러 전략 타입 불문 모두 처리
        Strategy infinite = mockStrategy(ACCOUNT_ID, StrategyType.INFINITE);
        Strategy privacy  = mockStrategy(ACCOUNT_ID, StrategyType.PRIVACY);
        TradingAccount account   = mockAccount(ACCOUNT_ID);
        TradingUserProfile user         = mockUser();
        BatchContext infiniteCtx = new BatchContext(infinite, mockCycle(infinite.id()), account, user);
        BatchContext privacyCtx  = new BatchContext(privacy,  mockCycle(privacy.id()),  account, user);

        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of(infinite, privacy));
        when(contextFactory.buildAll(List.of(infinite, privacy))).thenReturn(List.of(infiniteCtx, privacyCtx));

        scheduler.run();

        verify(useCase).placeOpenOrders(List.of(infiniteCtx, privacyCtx));
        assertThat(lockedJobResult).isTrue(); // 성공은 TTL까지 락 유지
        verify(heartbeatPort).pingOpen();
        verify(closeScheduler).schedule(LocalDate.of(2026, 10, 6));
    }

    @Test
    void run_noActiveStrategies_callsPlaceOpenOrdersWithEmptyList() throws InterruptedException {
        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of());
        when(contextFactory.buildAll(List.of())).thenReturn(List.of());

        scheduler.run();

        verify(useCase).placeOpenOrders(List.of());
        verify(heartbeatPort).pingOpen();
        verify(closeScheduler).schedule(LocalDate.of(2026, 10, 6));
    }

    @Test
    void run_interruptedException_restoresInterruptFlag() throws InterruptedException {
        Strategy strategy = mockStrategy(ACCOUNT_ID, StrategyType.INFINITE);
        BatchContext context = new BatchContext(strategy, mockCycle(strategy.id()), mockAccount(ACCOUNT_ID), mockUser());

        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of(strategy));
        when(contextFactory.buildAll(any())).thenReturn(List.of(context));
        doAnswer(invocation -> {
            Thread.currentThread().interrupt();
            throw new InterruptedException("interrupted");
        }).when(useCase).placeOpenOrders(anyList());

        try {
            scheduler.run();
        } catch (InterruptedException _) {
            // 인터럽트 플래그 복원 확인
        }

        assertThat(Thread.currentThread().isInterrupted()).isTrue();
        Thread.interrupted(); // 플래그 초기화
        verify(heartbeatPort, never()).pingOpen(); // 인터럽트 시 핑 도달 안 함
    }

    @Test
    void run_placeOpenOrdersException_publishesFailedLifecycleEvent() throws InterruptedException {
        Strategy strategy = mockStrategy(ACCOUNT_ID, StrategyType.INFINITE);
        BatchContext context = new BatchContext(strategy, mockCycle(strategy.id()), mockAccount(ACCOUNT_ID), mockUser());
        RuntimeException ex = new RuntimeException("Toss API 오류");

        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of(strategy));
        when(contextFactory.buildAll(any())).thenReturn(List.of(context));
        doThrow(ex).when(useCase).placeOpenOrders(any());

        scheduler.run();

        // notify 직접 호출 대신 FAILED 생명주기 이벤트 발행 — 이벤트는 예외 identity가 아닌 message만 담는다
        ArgumentCaptor<SchedulerLifecycleEvent> captor = ArgumentCaptor.forClass(SchedulerLifecycleEvent.class);
        verify(events).publishEvent(captor.capture());
        assertThat(captor.getValue().phase()).isEqualTo(SchedulerLifecycleEvent.Phase.FAILED);
        assertThat(captor.getValue().errorMessage()).isEqualTo("Toss API 오류");
        assertThat(lockedJobResult).isFalse(); // 락을 2시간 쥐면 수동 재실행이 막힌다
        verify(heartbeatPort, never()).pingOpen(); // 실패한 배치는 완료 신호를 보내지 않는다 — dead-man's switch가 감지
        verify(closeScheduler).schedule(LocalDate.of(2026, 10, 6));
    }

    @Test
    void run_lockNotAcquired_skipsSchedulerBody() throws InterruptedException {
        doReturn(false).when(schedulerLockService).tryRunJob(any(), any(), any());

        scheduler.run();

        verifyNoInteractions(strategyPort, contextFactory, useCase, events, heartbeatPort);
        verify(closeScheduler).schedule(LocalDate.of(2026, 10, 6));
    }

    @Test
    void resume_takesOverOpenLock_runsOpenBatch() throws InterruptedException {
        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of());
        when(contextFactory.buildAll(any())).thenReturn(List.of());

        scheduler.resume();

        verify(schedulerLockService).takeOverJob(eq("trading-open"), eq(Duration.ofHours(2)), any());
        verify(useCase).placeOpenOrders(List.of());
    }

    @Test
    void holiday_stillRequestsCloseReservationButSkipsOpenBatch() throws InterruptedException {
        when(calendar.findSession(any())).thenReturn(Optional.empty());

        scheduler.run();

        verify(closeScheduler).schedule(LocalDate.of(2026, 10, 6));
        verifyNoInteractions(useCase, schedulerLockService);
    }

    @Test
    void runNow_실패하면_락에_실패를_전달한다() throws InterruptedException {
        when(contextFactory.buildAll(any())).thenThrow(new IllegalStateException("DB 오류"));

        scheduler.runNow();

        assertThat(lockedJobResult).isFalse();
    }

    @Test
    void resume_실패하면_락에_실패를_전달한다() throws InterruptedException {
        when(contextFactory.buildAll(any())).thenThrow(new IllegalStateException("DB 오류"));

        scheduler.resume();

        assertThat(lockedJobResult).isFalse();
    }
}
