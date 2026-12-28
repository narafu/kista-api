package com.kista.tradingcore.trading.adapter.in.schedule;

import com.kista.tradingcore.trading.domain.model.UnreportedDay;
import com.kista.shared.platform.scheduling.SchedulerJobRunner;
import com.kista.shared.platform.scheduling.SchedulerLifecycleEvent;
import com.kista.shared.platform.scheduling.SchedulerLockService;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.domain.model.MarketSessionTimes;
import com.kista.tradingcore.trading.application.port.output.TradingBatchRunPort;
import com.kista.tradingcore.trading.domain.model.TradingBatchPhase;
import com.kista.tradingcore.trading.domain.model.TradingAccount;
import com.kista.tradingcore.trading.domain.model.BatchContext;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyCycle;
import com.kista.tradingcore.trading.domain.model.TradingUserProfile;
import com.kista.tradingcore.trading.application.service.TradingExecutionFacade;
import com.kista.tradingcore.trading.application.port.output.HeartbeatPort;
import com.kista.tradingcore.trading.application.port.output.StrategyPort;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.trading.application.port.output.TradingErrorReportPort;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.support.TradingFixtures;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.stubbing.Answer;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.TaskScheduler;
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
import java.util.Set;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.*;
import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.shared.kernel.StrategyTicker;

@ExtendWith(MockitoExtension.class)
class TradingCloseSchedulerTest {

    @Mock TradingExecutionFacade useCase;
    @Mock StrategyPort strategyPort;
    @Mock TradingUserProfilePort userProfilePort;
    @Mock SchedulerLockService schedulerLockService;
    @Mock BatchContextFactory contextFactory;
    @Mock ApplicationEventPublisher events;
    @Mock HeartbeatPort heartbeatPort;
    @Mock TradingErrorReportPort errorReportPort;
    @Mock MarketCalendarPort calendar;
    @Mock TradingBatchRunPort batchRunPort;
    @Mock TaskScheduler taskScheduler;
    @Mock ScheduledFuture<?> future;
    @Mock Clock clock;

    Instant now = Instant.parse("2026-10-06T19:30:00Z");
    private static final LocalDate DATE = LocalDate.of(2026, 10, 7);

    TradingCloseScheduler scheduler;
    Boolean lockedJobResult; // 락 서비스에 돌려준 성공 여부 — 실행되지 않았으면 null

    private static final UUID USER_ID    = UUID.randomUUID();
    private static final List<UUID> ACTIVE_USER_IDS = List.of(USER_ID); // 활성 사용자 id — 전략 조회에 그대로 전달돼야 한다
    private static final UUID ACCOUNT_ID = UUID.randomUUID();
    private static final UUID CYCLE_ID   = UUID.randomUUID();

    private TradingAccount mockAccount() {
        return TradingFixtures.tradingAccount(ACCOUNT_ID, USER_ID);
    }

    private Strategy mockStrategy() {
        return aStrategy().id(CYCLE_ID).accountId(ACCOUNT_ID).build();
    }

    private StrategyCycle mockStrategyCycle(UUID strategyId) {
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
        lenient().when(userProfilePort.findActiveUserIds()).thenReturn(ACTIVE_USER_IDS);
        scheduler = new TradingCloseScheduler(useCase, strategyPort, userProfilePort, schedulerLockService, contextFactory, jobRunner,
                heartbeatPort, errorReportPort, clock, calendar, batchRunPort, taskScheduler,
                new TradingBatchSerialExecutor());
        lenient().doReturn(future).when(taskScheduler).schedule(any(Runnable.class), any(Instant.class)); // 접수 뒤 리포트 예약 등록용 기본값
        lenient().when(clock.withZone(TimeZones.KST)).thenReturn(clock);
        lenient().when(clock.getZone()).thenReturn(TimeZones.KST);
        lenient().when(clock.instant()).thenAnswer(_ -> now);
        lenient().when(calendar.findSession(any())).thenAnswer(invocation -> {
            LocalDate date = invocation.getArgument(0);
            int closeHour = date.getMonthValue() == 12 ? 6 : 5;
            return Optional.of(new MarketSessionTimes(date.minusDays(1).atTime(22, 30).atZone(TimeZones.KST).toInstant(),
                    date.atTime(closeHour, 0).atZone(TimeZones.KST).toInstant()));
        });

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
        // 리포트 경로 — 멱등이라 성패와 무관하게 끝나면 락을 푼다
        Answer<Boolean> runTask = invocation -> {
            invocation.getArgument(2, SchedulerLockService.LockedTask.class).run();
            return true;
        };
        lenient().doAnswer(runTask).when(schedulerLockService).tryRun(any(), any(), any());
        lenient().doAnswer(runTask).when(schedulerLockService).takeOver(any(), any(), any());
    }

    private void fire() {
        now = Instant.parse("2026-10-06T19:00:00Z");
        doReturn(future).when(taskScheduler).schedule(any(Runnable.class), any(Instant.class));
        scheduler.schedule(DATE);
        ArgumentCaptor<Runnable> callback = ArgumentCaptor.forClass(Runnable.class);
        verify(taskScheduler, atLeastOnce()).schedule(callback.capture(), any(Instant.class));
        now = Instant.parse("2026-10-06T19:30:00Z");
        callback.getAllValues().get(0).run();
    }

    // 접수가 끝나면 체크포인트가 DONE이 되는 상황(리포트할 게 없는 날) — 접수 완료 뒤 핑 검증용
    private AtomicReference<TradingBatchPhase> phaseSetByPlace(TradingBatchPhase afterPlace) throws InterruptedException {
        AtomicReference<TradingBatchPhase> phase = new AtomicReference<>();
        lenient().when(batchRunPort.findPhase(any(), any())).thenAnswer(_ -> Optional.ofNullable(phase.get()));
        doAnswer(_ -> {
            phase.set(afterPlace);
            return null;
        }).when(useCase).executeBatchNow(any(), any());
        return phase;
    }

    private void runNow(ZonedDateTime time) throws InterruptedException {
        now = time.toInstant();
        scheduler.runNow();
    }

    @Test
    void run_callsExecuteBatchWithAllContexts() throws InterruptedException {
        phaseSetByPlace(TradingBatchPhase.DONE); // 접수 단계에서 끝난 날 — 리포트 대기 없이 핑
        Strategy strategy = mockStrategy();
        StrategyCycle cycle = mockStrategyCycle(strategy.id());
        TradingAccount account = mockAccount();
        TradingUserProfile user = mockUser();
        BatchContext context = new BatchContext(strategy, cycle, account, user);

        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of(strategy));
        when(contextFactory.buildAll(List.of(strategy))).thenReturn(List.of(context));

        fire();

        verify(useCase).executeBatchNow(List.of(context), DATE);
        assertThat(lockedJobResult).isTrue(); // 성공은 TTL까지 락 유지
        verify(heartbeatPort).pingClose();
    }

    @Test
    void run_addsPausedStrategiesWithOrders_activeWinsOnDuplicate() throws InterruptedException {
        Strategy active = mockStrategy();
        Strategy pausedOnly = aStrategy()
                .accountId(ACCOUNT_ID)
                .status(StrategyStatus.PAUSED)
                .ticker(StrategyTicker.TQQQ)
                .build();
        Strategy pausedDuplicate = active.withStatus(StrategyStatus.PAUSED); // 두 쿼리 사이 정지된 같은 전략
        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of(active));
        when(strategyPort.findNotActiveWithReportableOrders(eq(DATE), eq(ACTIVE_USER_IDS)))
                .thenReturn(List.of(pausedDuplicate, pausedOnly));
        when(contextFactory.buildAll(List.of(active, pausedOnly))).thenReturn(List.of());

        fire();

        verify(contextFactory).buildAll(List.of(active, pausedOnly));
    }

    @Test
    void run_noActiveStrategies_callsExecuteBatchWithEmptyList() throws InterruptedException {
        phaseSetByPlace(TradingBatchPhase.DONE); // 접수 단계에서 끝난 날 — 리포트 대기 없이 핑
        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of());
        when(contextFactory.buildAll(List.of())).thenReturn(List.of());

        fire();

        verify(useCase).executeBatchNow(List.of(), DATE);
        verify(heartbeatPort).pingClose();
    }

    @Test
    void run_interruptedException_restoresInterruptFlag() throws InterruptedException {
        Strategy strategy = mockStrategy();
        BatchContext context = new BatchContext(strategy, mockStrategyCycle(strategy.id()), mockAccount(), mockUser());

        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of(strategy));
        when(contextFactory.buildAll(any())).thenReturn(List.of(context));
        doAnswer(invocation -> {
            Thread.currentThread().interrupt();
            throw new InterruptedException("interrupted");
        }).when(useCase).executeBatchNow(anyList(), any());

        fire();

        assertThat(Thread.currentThread().isInterrupted()).isTrue();
        Thread.interrupted(); // 플래그 초기화
        verify(heartbeatPort, never()).pingClose(); // 인터럽트 시 핑 도달 안 함
    }

    @Test
    void run_executeBatchException_publishesFailedLifecycleEvent() throws InterruptedException {
        Strategy strategy = mockStrategy();
        BatchContext context = new BatchContext(strategy, mockStrategyCycle(strategy.id()), mockAccount(), mockUser());
        RuntimeException ex = new RuntimeException("Toss API 호출 실패");

        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of(strategy));
        when(contextFactory.buildAll(any())).thenReturn(List.of(context));
        doThrow(ex).when(useCase).executeBatchNow(any(), any());

        fire();

        // notify 직접 호출 대신 FAILED 생명주기 이벤트 발행 — 이벤트는 예외 identity가 아닌 message만 담는다
        ArgumentCaptor<SchedulerLifecycleEvent> captor = ArgumentCaptor.forClass(SchedulerLifecycleEvent.class);
        verify(events).publishEvent(captor.capture());
        assertThat(captor.getValue().phase()).isEqualTo(SchedulerLifecycleEvent.Phase.FAILED);
        assertThat(captor.getValue().errorMessage()).isEqualTo("Toss API 호출 실패");
        assertThat(lockedJobResult).isFalse(); // 락을 3시간 쥐면 접수 창 안의 수동 재실행이 막힌다
        verify(heartbeatPort, never()).pingClose(); // 실패한 배치는 완료 신호를 보내지 않는다 — dead-man's switch가 감지
    }

    @Test
    void runNow_insidePlacementWindow_runsImmediateBatch() throws InterruptedException {
        // DST 2026-10-07(수) 04:40 KST — 장마감 05:00, 접수 마감 04:50 전
        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of());
        when(contextFactory.buildAll(any())).thenReturn(List.of());

        runNow(ZonedDateTime.of(2026, 10, 7, 4, 40, 0, 0, TimeZones.KST));

        verify(useCase).executeBatchNow(List.of(), DATE);
        verifyNoInteractions(errorReportPort);
    }

    @Test
    void runNow_afterPlacementCutoff_rejectsWithAdminAlert() throws InterruptedException {
        // DST 04:55 KST — 접수 마감(04:50) 경과: LOC가 다음 세션으로 넘어가므로 거부
        runNow(ZonedDateTime.of(2026, 10, 7, 4, 55, 0, 0, TimeZones.KST));

        verify(errorReportPort).reportError(any(IllegalStateException.class));
        verifyNoInteractions(schedulerLockService, useCase);
    }

    @Test
    void runNow_windowBoundaries_dstAndNonDst() throws InterruptedException {
        lenient().when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of());
        lenient().when(contextFactory.buildAll(any())).thenReturn(List.of());
        // 경계 포함 판정: 시작(04:30) 포함, 접수 마감(장마감-10분) 미포함 — DST 장마감 05:00, 비DST 06:00
        runNow(ZonedDateTime.of(2026, 10, 7, 4, 30, 0, 0, TimeZones.KST));
        runNow(ZonedDateTime.of(2026, 12, 2, 5, 49, 0, 0, TimeZones.KST));
        runNow(ZonedDateTime.of(2026, 10, 7, 4, 50, 0, 0, TimeZones.KST));
        runNow(ZonedDateTime.of(2026, 12, 2, 5, 50, 0, 0, TimeZones.KST));

        verify(useCase).executeBatchNow(List.of(), DATE);
        verify(useCase).executeBatchNow(List.of(), LocalDate.of(2026, 12, 2));
        verify(errorReportPort, times(2)).reportError(any(IllegalStateException.class));
    }

    @Test
    void runNow_eveningBeforeCron_rejects() throws InterruptedException {
        // 23:00 KST — 다음 거래일 세션이라 당일 KST 거래일 기준 마감 배치와 어긋난다
        runNow(ZonedDateTime.of(2026, 10, 7, 23, 0, 0, 0, TimeZones.KST));
        runNow(ZonedDateTime.of(2026, 10, 7, 3, 20, 0, 0, TimeZones.KST)); // 마감(05:00) 90분 전 이전

        verify(errorReportPort, times(2)).reportError(any(IllegalStateException.class));
        verifyNoInteractions(schedulerLockService, useCase);
    }

    @Test
    void run_lockNotAcquired_skipsSchedulerBody() throws InterruptedException {
        doReturn(false).when(schedulerLockService).tryRunJob(any(), any(), any());

        fire();

        verifyNoInteractions(strategyPort, contextFactory, useCase, events, heartbeatPort);
    }

    @Test
    void resume_takesOverCloseLock_runsFullBatch() throws InterruptedException {
        phaseSetByPlace(TradingBatchPhase.DONE); // 접수 단계에서 끝난 날 — 리포트 대기 없이 핑
        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of());
        when(contextFactory.buildAll(any())).thenReturn(List.of());

        scheduler.resume();

        verify(schedulerLockService).takeOverJob(eq("trading-close"), eq(Duration.ofHours(3)), any());
        verify(useCase).executeBatchNow(List.of(), DATE);
        verify(heartbeatPort).pingClose();
    }

    @Test
    void resumeReport_beforeReportTime_onlyReserves() throws InterruptedException {
        // now 04:30 KST — 마감(05:00)+20분 전
        doReturn(future).when(taskScheduler).schedule(any(Runnable.class), any(Instant.class));
        when(batchRunPort.findPhase(any(), eq(DATE))).thenReturn(Optional.of(TradingBatchPhase.PLACED));

        scheduler.resumeReport();

        verify(taskScheduler).schedule(any(Runnable.class), eq(Instant.parse("2026-10-06T20:20:00Z")));
        verifyNoInteractions(useCase, heartbeatPort);
        verify(schedulerLockService, never()).takeOver(any(), any(), any());
    }

    @Test
    void resumeReport_afterReportTime_takesOverAndReportsWithoutCloseNotice() throws InterruptedException {
        now = Instant.parse("2026-10-06T20:30:00Z"); // 마감 +30분
        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of());
        when(contextFactory.buildAll(any())).thenReturn(List.of());
        when(batchRunPort.findPhase(any(), eq(DATE))).thenReturn(Optional.of(TradingBatchPhase.PLACED));

        scheduler.resumeReport();

        verify(schedulerLockService).takeOver(eq("trading-close-report"), eq(Duration.ofHours(3)), any());
        verify(schedulerLockService).release("trading-close-report"); // 리포트 락은 끝나면 바로 푼다
        verify(useCase).reportClose(List.of(), DATE, false, true);
        verify(useCase, never()).executeBatchNow(any(), any());
        verify(heartbeatPort).pingClose();
    }

    // --- CLOSE_REPORT 예약 ---

    @Test
    void schedule_registersReportReservationAtClosePlus20Minutes() {
        now = Instant.parse("2026-10-06T13:00:00Z");
        doReturn(future).when(taskScheduler).schedule(any(Runnable.class), any(Instant.class));

        scheduler.schedule(DATE);

        verify(taskScheduler).schedule(any(Runnable.class), eq(Instant.parse("2026-10-06T19:30:00Z"))); // 접수: 마감 -30분
        verify(taskScheduler).schedule(any(Runnable.class), eq(Instant.parse("2026-10-06T20:20:00Z"))); // 리포트: 마감 +20분
    }

    @Test
    void reconcile_registersReportReservationForToday() {
        now = Instant.parse("2026-10-06T13:00:00Z");
        doReturn(future).when(taskScheduler).schedule(any(Runnable.class), any(Instant.class));

        scheduler.reconcile();

        verify(taskScheduler).schedule(any(Runnable.class), eq(Instant.parse("2026-10-06T20:20:00Z")));
    }

    // 리포트 콜백 — 두 번째 등록(접수 콜백 다음)을 꺼내 실행한다
    private Runnable reportCallback() {
        now = Instant.parse("2026-10-06T13:00:00Z");
        doReturn(future).when(taskScheduler).schedule(any(Runnable.class), any(Instant.class));
        scheduler.schedule(DATE);
        ArgumentCaptor<Runnable> callback = ArgumentCaptor.forClass(Runnable.class);
        verify(taskScheduler).schedule(callback.capture(), eq(Instant.parse("2026-10-06T20:20:00Z")));
        now = Instant.parse("2026-10-06T20:20:00Z");
        return callback.getValue();
    }

    @Test
    void reportCallback_placed_reportsWithCloseNoticeAndPings() throws InterruptedException {
        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of());
        when(contextFactory.buildAll(any())).thenReturn(List.of());
        when(batchRunPort.findPhase(any(), eq(DATE))).thenReturn(Optional.empty());
        Runnable callback = reportCallback();
        when(batchRunPort.findPhase(any(), eq(DATE))).thenReturn(Optional.of(TradingBatchPhase.PLACED));
        when(useCase.reportClose(List.of(), DATE, true, false)).thenReturn(Set.of());

        callback.run();

        // 접수 락(trading-close)은 성공 후 TTL까지 유지되므로 리포트는 별도 락을 잡고 끝나면 푼다
        verify(schedulerLockService).tryRun(eq("trading-close-report"), eq(Duration.ofHours(3)), any());
        verify(schedulerLockService).release("trading-close-report");
        verify(useCase).reportClose(List.of(), DATE, true, false);
        verify(heartbeatPort).pingClose();
    }

    @Test
    void reportCallback_firedEarly_rebooksSameFireAtWithoutReporting() throws InterruptedException {
        Runnable callback = reportCallback();
        when(batchRunPort.findPhase(any(), eq(DATE))).thenReturn(Optional.of(TradingBatchPhase.PLACED));
        now = Instant.parse("2026-10-06T20:20:00Z").minusSeconds(5); // 마감 +20분 5초 전 조기 발화(1초 하한보다 이르게)

        callback.run();

        verify(useCase, never()).reportClose(any(), any(), anyBoolean(), anyBoolean());
        verify(taskScheduler, times(2)).schedule(any(Runnable.class), eq(Instant.parse("2026-10-06T20:20:00Z")));
    }

    @Test
    void reportCallback_lockNotAcquired_skipsWithoutAlert() throws InterruptedException {
        Runnable callback = reportCallback();
        doReturn(false).when(schedulerLockService).tryRun(any(), any(), any());

        callback.run();

        verify(useCase, never()).reportClose(any(), any(), anyBoolean(), anyBoolean());
        verifyNoInteractions(errorReportPort);
    }

    // 자동 접수가 성공하면 락이 TTL까지 남는다 — 202만 받은 관리자가 실행되지 않은 것을 알 수 있어야 한다
    @Test
    void runNow_락을_얻지_못하면_관리자에게_알린다() throws InterruptedException {
        doReturn(false).when(schedulerLockService).tryRunJob(any(), any(), any());

        runNow(ZonedDateTime.of(2026, 10, 7, 4, 40, 0, 0, TimeZones.KST));

        verifyNoInteractions(useCase);
        verify(errorReportPort).reportError(argThat(e -> e.getMessage().contains("[마감 접수 불가] 이미 실행 중")));
    }

    @Test
    void runNow_phasePlaced_alertsWithoutPlacing() throws InterruptedException {
        when(batchRunPort.findPhase(any(), eq(DATE))).thenReturn(Optional.of(TradingBatchPhase.PLACED));

        runNow(ZonedDateTime.of(2026, 10, 7, 4, 40, 0, 0, TimeZones.KST));

        verify(useCase, never()).executeBatchNow(any(), any());
        verify(errorReportPort).reportError(argThat(e -> e.getMessage().contains("[마감 접수 불가] 접수 완료 후 리포트 대기 중 — 거래일 " + DATE)));
        assertThat(lockedJobResult).isTrue();
    }

    @Test
    void reportCallback_deferredTickers_schedulesRetryTenMinutesLater() throws InterruptedException {
        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of());
        when(contextFactory.buildAll(any())).thenReturn(List.of());
        Runnable callback = reportCallback();
        when(batchRunPort.findPhase(any(), eq(DATE))).thenReturn(Optional.of(TradingBatchPhase.PLACED));
        when(useCase.reportClose(List.of(), DATE, true, false)).thenReturn(Set.of(StrategyTicker.TQQQ));

        callback.run();

        verify(taskScheduler).schedule(any(Runnable.class), eq(now.plus(Duration.ofMinutes(10))));
    }

    @Test
    void reportRetryCallback_reportsWithoutCloseNoticeButAlertsDeferred() throws InterruptedException {
        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of());
        when(contextFactory.buildAll(any())).thenReturn(List.of());
        Runnable callback = reportCallback();
        when(batchRunPort.findPhase(any(), eq(DATE))).thenReturn(Optional.of(TradingBatchPhase.PLACED));
        when(useCase.reportClose(List.of(), DATE, true, false)).thenReturn(Set.of(StrategyTicker.TQQQ));
        callback.run();
        ArgumentCaptor<Runnable> retry = ArgumentCaptor.forClass(Runnable.class);
        verify(taskScheduler).schedule(retry.capture(), eq(now.plus(Duration.ofMinutes(10))));
        now = now.plus(Duration.ofMinutes(10));

        retry.getValue().run();

        verify(useCase).reportClose(List.of(), DATE, false, true);
    }

    @Test
    void autoPlaceCallback_phasePlaced_runsNeitherPlaceNorReport() throws InterruptedException {
        now = Instant.parse("2026-10-06T19:00:00Z");
        doReturn(future).when(taskScheduler).schedule(any(Runnable.class), any(Instant.class));
        scheduler.schedule(DATE);
        ArgumentCaptor<Runnable> callback = ArgumentCaptor.forClass(Runnable.class);
        verify(taskScheduler, atLeastOnce()).schedule(callback.capture(), any(Instant.class));
        when(batchRunPort.findPhase(any(), eq(DATE))).thenReturn(Optional.of(TradingBatchPhase.PLACED));
        now = Instant.parse("2026-10-06T19:30:00Z");

        callback.getAllValues().get(0).run();

        verify(useCase, never()).executeBatchNow(any(), any());
        verify(useCase, never()).reportClose(any(), any(), anyBoolean(), anyBoolean());
        assertThat(lockedJobResult).isTrue();
    }

    @Test
    void afterPlace_phaseDone_pings() throws InterruptedException {
        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of());
        when(contextFactory.buildAll(any())).thenReturn(List.of());
        phaseSetByPlace(TradingBatchPhase.DONE);

        fire();

        verify(heartbeatPort).pingClose();
    }

    @Test
    void afterPlace_phasePlaced_doesNotPingAndRegistersReport() throws InterruptedException {
        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of());
        when(contextFactory.buildAll(any())).thenReturn(List.of());
        phaseSetByPlace(TradingBatchPhase.PLACED);

        fire();

        verify(heartbeatPort, never()).pingClose(); // 리포트 완료 핑이 대신한다
        verify(taskScheduler, atLeastOnce()).schedule(any(Runnable.class), eq(Instant.parse("2026-10-06T20:20:00Z")));
    }

    @Test
    void schedule_usesActualEarlyCloseAndSuppressesDuplicates() {
        now = Instant.parse("2026-10-06T13:00:00Z");
        Instant close = Instant.parse("2026-10-06T17:00:00Z");
        when(calendar.findSession(DATE)).thenReturn(Optional.of(new MarketSessionTimes(now, close)));
        doReturn(future).when(taskScheduler).schedule(any(Runnable.class), any(Instant.class));

        scheduler.schedule(DATE);
        scheduler.schedule(DATE);

        verify(taskScheduler).schedule(any(Runnable.class), eq(close.minus(Duration.ofMinutes(30))));
    }

    @Test
    void reconcile_changedCloseReschedulesAndPastTodayIsSilent() {
        now = Instant.parse("2026-10-06T13:00:00Z"); // 10-06 22:00 KST — 오늘(10-06) 예약 시각은 이미 지남
        Instant close = Instant.parse("2026-10-06T20:00:00Z");
        Instant earlyClose = Instant.parse("2026-10-06T17:00:00Z");
        doReturn(future).when(taskScheduler).schedule(any(Runnable.class), any(Instant.class));
        scheduler.schedule(DATE);
        doReturn(Optional.of(new MarketSessionTimes(now, earlyClose))).when(calendar).findSession(DATE);

        scheduler.reconcile();

        verify(future, times(2)).cancel(false); // 접수 예약·리포트 예약
        verify(taskScheduler).schedule(any(Runnable.class), eq(close.minus(Duration.ofMinutes(30))));
        verify(taskScheduler).schedule(any(Runnable.class), eq(earlyClose.minus(Duration.ofMinutes(30))));
        verifyNoInteractions(errorReportPort);
    }

    // --- 보류된 마감 리포트 매시 재시도 — DATE 세션 마감 05:00 KST(= 10-06T20:00Z), 재시도는 05:40 KST부터 ---

    // 마감 접수가 끝나지 않은 날 — 접수된 주문은 리포트하되 핑은 보내지 않아 접수 누락이 가려지지 않게 한다
    @Test
    void 접수가_끝나지_않은_날의_리포트는_관리자에게_알리고_핑을_보내지_않는다() throws InterruptedException {
        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of());
        when(contextFactory.buildAll(any())).thenReturn(List.of());

        reconcileAt(RETRY_FROM, TradingBatchPhase.PLACING);
        ArgumentCaptor<Runnable> callback = ArgumentCaptor.forClass(Runnable.class);
        verify(taskScheduler).schedule(callback.capture(), eq(RETRY_FROM));
        callback.getValue().run();

        verify(useCase).reportClose(List.of(), DATE, false, true);
        verify(errorReportPort).reportError(argThat(e -> e.getMessage().contains("[마감 접수 미완료]")));

        // 조기 마감일은 리포트가 하트비트 슬롯(04:35)보다 먼저 DONE을 남긴다 — 그래도 핑하지 않는다
        when(batchRunPort.findPhase(any(), eq(DATE))).thenReturn(Optional.of(TradingBatchPhase.DONE));
        scheduler.pingHeartbeatSlot();
        verify(heartbeatPort, never()).pingClose();
    }

    private static final Instant RETRY_FROM = Instant.parse("2026-10-06T20:40:00Z");

    private void reconcileAt(Instant at, TradingBatchPhase phase) {
        now = at;
        lenient().when(batchRunPort.findPhase(any(), any())).thenReturn(Optional.empty());
        lenient().when(batchRunPort.findPhase(any(), eq(DATE))).thenReturn(Optional.ofNullable(phase));
        lenient().doReturn(future).when(taskScheduler).schedule(any(Runnable.class), any(Instant.class));
        scheduler.reconcile();
    }

    @Test
    void reconcile_deferredReportAfterRetryWindow_runsReportResume() throws InterruptedException {
        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of());
        when(contextFactory.buildAll(any())).thenReturn(List.of());

        reconcileAt(RETRY_FROM, TradingBatchPhase.PLACED);

        ArgumentCaptor<Runnable> callback = ArgumentCaptor.forClass(Runnable.class);
        verify(taskScheduler).schedule(callback.capture(), eq(RETRY_FROM));
        callback.getAllValues().get(0).run();
        verify(schedulerLockService).tryRun(eq("trading-close-report"), eq(Duration.ofHours(3)), any());
        verify(schedulerLockService).release("trading-close-report");
        verify(useCase).reportClose(List.of(), DATE, false, true);
        verify(useCase, never()).executeBatchNow(any(), any());
        verify(schedulerLockService, never()).takeOver(any(), any(), any());
    }

    // 지난 거래일 미리포트는 배치 단계와 무관하게 오래된 날부터 그 전략만 다시 리포트한다
    @Test
    void reconcile_unreportedPastDays_reportsOldestFirstForThoseStrategiesOnly() throws InterruptedException {
        LocalDate today = DATE.plusDays(1);
        Strategy missing = TradingFixtures.aStrategy().build();
        Strategy healthy = TradingFixtures.aStrategy().build();
        when(batchRunPort.findUnreportedBefore(today)).thenReturn(List.of(
                new UnreportedDay(missing.id(), DATE.minusDays(1), true), new UnreportedDay(missing.id(), DATE, true)));
        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of(missing, healthy));
        when(contextFactory.buildAll(any())).thenReturn(List.of());

        Instant at = today.atTime(0, 5).atZone(TimeZones.KST).toInstant();
        reconcileAt(at, TradingBatchPhase.DONE);
        ArgumentCaptor<Runnable> callback = ArgumentCaptor.forClass(Runnable.class);
        verify(taskScheduler).schedule(callback.capture(), eq(at));
        callback.getValue().run();

        var order = inOrder(useCase);
        order.verify(useCase).reportClose(List.of(), DATE.minusDays(1), false, true);
        order.verify(useCase).reportClose(List.of(), DATE, false, true);
        verify(contextFactory, times(2)).buildAll(List.of(missing));
    }

    // 오늘 리포트가 끝났고 결과 불명 주문의 정정을 기다리는 날만 남으면 다시 리포트할 게 없다 — 재시도를 예약하지 않는다
    @Test
    void reconcile_pastDayAwaitingCorrectionOnly_schedulesNoRetry() {
        LocalDate today = DATE.plusDays(1);
        when(batchRunPort.findUnreportedBefore(today)).thenReturn(List.of(new UnreportedDay(UUID.randomUUID(), DATE, false)));

        Instant at = today.atTime(0, 5).atZone(TimeZones.KST).toInstant();
        reconcileAt(at, TradingBatchPhase.DONE);

        verify(taskScheduler, never()).schedule(any(Runnable.class), eq(at));
    }

    // 재리포트는 다시 리포트할 날만 — 정정을 기다리는 날의 전략은 리포트하지 않는다
    @Test
    void reconcile_unreportedPastDays_skipsDaysAwaitingCorrection() throws InterruptedException {
        LocalDate today = DATE.plusDays(1);
        Strategy missing = TradingFixtures.aStrategy().build();
        Strategy waiting = TradingFixtures.aStrategy().build();
        when(batchRunPort.findUnreportedBefore(today)).thenReturn(List.of(
                new UnreportedDay(waiting.id(), DATE.minusDays(1), false), new UnreportedDay(missing.id(), DATE, true)));
        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of(missing, waiting));
        when(contextFactory.buildAll(any())).thenReturn(List.of());

        Instant at = today.atTime(0, 5).atZone(TimeZones.KST).toInstant();
        reconcileAt(at, TradingBatchPhase.DONE);
        ArgumentCaptor<Runnable> callback = ArgumentCaptor.forClass(Runnable.class);
        verify(taskScheduler).schedule(callback.capture(), eq(at));
        callback.getValue().run();

        verify(useCase).reportClose(List.of(), DATE, false, true);
        verify(useCase, never()).reportClose(any(), eq(DATE.minusDays(1)), anyBoolean(), anyBoolean());
        verify(contextFactory).buildAll(List.of(missing));
        verify(contextFactory, never()).buildAll(List.of(waiting));
    }

    @Test
    void reconcile_deferredReportPending_doesNotScheduleTwice() {
        reconcileAt(RETRY_FROM, TradingBatchPhase.PLACED);
        scheduler.reconcile(); // 앞 예약(future.isDone()=false)이 아직 대기 중

        verify(taskScheduler, times(1)).schedule(any(Runnable.class), eq(RETRY_FROM));
    }

    @Test
    void reconcile_placedBeforeRetryWindow_schedulesNothing() {
        reconcileAt(RETRY_FROM.minusSeconds(1), TradingBatchPhase.PLACED);

        // 내일 마감 예약만 있고 지금 시각 1회 예약(재시도)은 없다
        verify(taskScheduler, never()).schedule(any(Runnable.class), eq(RETRY_FROM.minusSeconds(1)));
    }

    @Test
    void reconcile_reportDone_schedulesNothing() {
        reconcileAt(RETRY_FROM, TradingBatchPhase.DONE);

        verify(taskScheduler, never()).schedule(any(Runnable.class), eq(RETRY_FROM));
    }

    @Test
    void reconcile_deferredReportLockHeld_skipsSilentlyWithoutTakeOver() throws InterruptedException {
        doReturn(false).when(schedulerLockService).tryRun(any(), any(), any());

        reconcileAt(RETRY_FROM, TradingBatchPhase.PLACED);
        ArgumentCaptor<Runnable> callback = ArgumentCaptor.forClass(Runnable.class);
        verify(taskScheduler).schedule(callback.capture(), eq(RETRY_FROM));
        callback.getAllValues().get(0).run();

        verify(schedulerLockService, never()).takeOver(any(), any(), any());
        verifyNoInteractions(useCase, errorReportPort);
    }

    @Test
    void callback_firesSlightlyEarly_stillRuns() throws InterruptedException {
        now = Instant.parse("2026-10-06T19:00:00Z");
        doReturn(future).when(taskScheduler).schedule(any(Runnable.class), any(Instant.class));
        scheduler.schedule(DATE);
        ArgumentCaptor<Runnable> callback = ArgumentCaptor.forClass(Runnable.class);
        verify(taskScheduler, atLeastOnce()).schedule(callback.capture(), any(Instant.class));
        now = Instant.parse("2026-10-06T19:29:30Z"); // 예약 시각(19:30Z)보다 30초 일찍 발화

        callback.getAllValues().get(0).run();

        verify(useCase).executeBatchNow(any(), any());
        verifyNoInteractions(errorReportPort);
    }

    @Test
    void schedule_holidayAndDoneDoNotRegister() {
        now = Instant.parse("2026-10-06T13:00:00Z");
        LocalDate holiday = DATE.plusDays(1);
        when(calendar.findSession(holiday)).thenReturn(Optional.empty());
        lenient().when(batchRunPort.findPhase(any(), any())).thenReturn(Optional.empty());
        when(batchRunPort.findPhase(any(), eq(DATE))).thenReturn(Optional.of(TradingBatchPhase.DONE));

        scheduler.schedule(holiday);
        scheduler.schedule(DATE);

        verifyNoInteractions(taskScheduler, errorReportPort);
    }

    @Test
    void schedule_missingDataAndRejectedRegistrationAlert() {
        now = Instant.parse("2026-10-06T13:00:00Z");
        when(calendar.findSession(DATE)).thenThrow(new IllegalStateException("missing"));
        scheduler.schedule(DATE);
        doReturn(Optional.of(new MarketSessionTimes(now, now.plusSeconds(3600)))).when(calendar).findSession(DATE); // 위 thenThrow stub 재호출 방지
        doThrow(new IllegalStateException("rejected")).when(taskScheduler).schedule(any(Runnable.class), any(Instant.class));
        scheduler.schedule(DATE);

        verify(errorReportPort, times(2)).reportError(any(IllegalStateException.class)); // 접수 예약 실패만 알린다(리포트 예약 실패는 로그만)
    }

    @Test
    void callback_afterCutoffAlertsWithoutExecuting() {
        now = Instant.parse("2026-10-06T19:00:00Z");
        doReturn(future).when(taskScheduler).schedule(any(Runnable.class), any(Instant.class));
        scheduler.schedule(DATE);
        ArgumentCaptor<Runnable> callback = ArgumentCaptor.forClass(Runnable.class);
        verify(taskScheduler, atLeastOnce()).schedule(callback.capture(), any(Instant.class));
        now = Instant.parse("2026-10-06T19:50:00Z");

        callback.getAllValues().get(0).run();

        verify(errorReportPort).reportError(any(IllegalStateException.class));
        verifyNoInteractions(useCase, heartbeatPort);
        assertThat(lockedJobResult).isFalse();
    }

    @Test
    void 수동_접수가_끝나_락이_남은_날은_자동_예약이_누락_알림을_보내지_않는다() throws InterruptedException {
        doReturn(false).when(schedulerLockService).tryRunJob(any(), any(), any());
        // 예약 등록 때는 접수 전, 발화 때는 그 사이 끝난 수동 접수
        when(batchRunPort.findPhase(any(), eq(DATE))).thenReturn(Optional.empty(), Optional.of(TradingBatchPhase.PLACED));

        fire();

        verify(schedulerLockService).tryRunJob(any(), any(), any()); // 접수 예약이 실제로 발화했는지
        verifyNoInteractions(useCase, errorReportPort);
    }

    @Test
    void 접수가_끝나지_않았는데_락을_못_얻으면_누락을_알린다() throws InterruptedException {
        doReturn(false).when(schedulerLockService).tryRunJob(any(), any(), any());
        when(batchRunPort.findPhase(any(), eq(DATE))).thenReturn(Optional.of(TradingBatchPhase.PLACING));

        fire();

        verify(errorReportPort).reportError(any(IllegalStateException.class));
    }

    @Test
    void callback_doneAfterReservationDoesNotRun() {
        now = Instant.parse("2026-10-06T19:00:00Z");
        doReturn(future).when(taskScheduler).schedule(any(Runnable.class), any(Instant.class));
        scheduler.schedule(DATE);
        ArgumentCaptor<Runnable> callback = ArgumentCaptor.forClass(Runnable.class);
        verify(taskScheduler, atLeastOnce()).schedule(callback.capture(), any(Instant.class));
        when(batchRunPort.findPhase(any(), eq(DATE))).thenReturn(Optional.of(TradingBatchPhase.DONE));
        now = Instant.parse("2026-10-06T19:30:00Z");

        callback.getAllValues().get(0).run();

        verifyNoInteractions(useCase, heartbeatPort);
        assertThat(lockedJobResult).isTrue();
    }

    @Test
    void callback_exceptionIsReportedToAdmin() throws InterruptedException {
        now = Instant.parse("2026-10-06T19:00:00Z");
        doReturn(future).when(taskScheduler).schedule(any(Runnable.class), any(Instant.class));
        scheduler.schedule(DATE);
        ArgumentCaptor<Runnable> callback = ArgumentCaptor.forClass(Runnable.class);
        verify(taskScheduler, atLeastOnce()).schedule(callback.capture(), any(Instant.class));
        doThrow(new IllegalStateException("lock failed")).when(schedulerLockService).tryRunJob(any(), any(), any());

        callback.getAllValues().get(0).run();

        verify(errorReportPort).reportError(any(IllegalStateException.class));
    }

    // 04:35 하트비트 슬롯 — now는 KST DATE 04:30

    @Test
    void heartbeatSlotCron_firesAfterHealthchecksCloseSlot() {
        // healthchecks.io 마감 체크 cron "30 4 * * 2-6"(Asia/Seoul) — 슬롯 전 핑은 그날 몫으로 세지 않는다
        ZonedDateTime evening = ZonedDateTime.of(2026, 11, 26, 23, 0, 0, 0, TimeZones.KST); // 목 — 다음 슬롯은 금 04:30
        ZonedDateTime fire = CronExpression.parse(TradingCloseScheduler.HEARTBEAT_SLOT_CRON).next(evening);
        ZonedDateTime healthchecksSlot = CronExpression.parse("0 30 4 * * TUE-SAT").next(evening);

        assertThat(fire).isAfter(healthchecksSlot);
        assertThat(fire).isBefore(healthchecksSlot.plusHours(2)); // grace 2h 안
    }

    @Test
    void heartbeatSlot_holidayWithoutSession_pings() {
        doReturn(Optional.empty()).when(calendar).findSession(DATE);

        scheduler.pingHeartbeatSlot();

        verify(heartbeatPort).pingClose();
    }

    @Test
    void heartbeatSlot_earlyCloseBatchAlreadyDone_pings() {
        when(batchRunPort.findPhase(any(), eq(DATE))).thenReturn(Optional.of(TradingBatchPhase.DONE));

        scheduler.pingHeartbeatSlot();

        verify(heartbeatPort).pingClose();
    }

    @Test
    void heartbeatSlot_regularDayBatchStillPending_doesNotPing() {
        // 비DST 05:30 배치 전 — 배치 완료 핑이 대신 간다
        when(batchRunPort.findPhase(any(), eq(DATE))).thenReturn(Optional.of(TradingBatchPhase.PLACED));

        scheduler.pingHeartbeatSlot();

        verify(heartbeatPort, never()).pingClose();
    }

    @Test
    void heartbeatSlot_calendarNotLoaded_doesNotPingOrThrow() {
        doThrow(new IllegalStateException("시장 세션 미적재")).when(calendar).findSession(DATE);

        scheduler.pingHeartbeatSlot();

        verify(heartbeatPort, never()).pingClose();
    }

    @Test
    void runNow_실패하면_락에_실패를_전달해_뒤이은_자동_접수를_막지_않는다() throws InterruptedException {
        when(contextFactory.buildAll(any())).thenThrow(new IllegalStateException("DB 오류"));

        runNow(ZonedDateTime.of(2026, 10, 7, 4, 40, 0, 0, TimeZones.KST));

        assertThat(lockedJobResult).isFalse();
    }

    @Test
    void resume_실패하면_락에_실패를_전달한다() throws InterruptedException {
        when(contextFactory.buildAll(any())).thenThrow(new IllegalStateException("DB 오류"));

        scheduler.resume();

        assertThat(lockedJobResult).isFalse();
    }

    @Test
    void run_실패해도_락_획득_실패로_잘못_알리지_않는다() throws InterruptedException {
        when(contextFactory.buildAll(any())).thenThrow(new IllegalStateException("DB 오류"));

        fire();

        verifyNoInteractions(errorReportPort); // 실패는 FAILED 이벤트가 알린다
    }

    @Test
    void runNow_접수_도중_끊긴_날이면_이중_접수_확인을_알리고_실행한다() throws InterruptedException {
        when(batchRunPort.findPhase(any(), eq(DATE))).thenReturn(Optional.of(TradingBatchPhase.PLACING));
        when(contextFactory.buildAll(any())).thenReturn(List.of());

        runNow(ZonedDateTime.of(2026, 10, 7, 4, 40, 0, 0, TimeZones.KST));

        verify(errorReportPort).reportError(argThat(e -> e.getMessage().contains("이중 접수 확인 필요")));
        verify(useCase).executeBatchNow(List.of(), DATE);
    }

    // 접수가 끝나지 않은 날(중단·미실행)도 재시도 대상이다 — 매시 재시도가 이미 접수된 주문의 리포트를 이어받는다
    @Test
    void reconcile_placementUnfinished_schedulesRetry() {
        reconcileAt(RETRY_FROM, TradingBatchPhase.PLACING);
        verify(taskScheduler).schedule(any(Runnable.class), eq(RETRY_FROM));
    }

    @Test
    void reconcile_closeNeverRan_schedulesRetry() {
        reconcileAt(RETRY_FROM, null);
        verify(taskScheduler).schedule(any(Runnable.class), eq(RETRY_FROM));
    }

    // 휴장일은 배치 행이 없어도 기다릴 리포트가 없다
    @Test
    void reconcile_holidayWithoutUnreportedDays_schedulesNothing() {
        doReturn(Optional.empty()).when(calendar).findSession(any());
        reconcileAt(RETRY_FROM, null);
        verify(taskScheduler, never()).schedule(any(Runnable.class), any(Instant.class));
    }

    @Test
    void reconcile_afterMidnightWithReportDone_doesNotAlert() {
        reconcileAt(DATE.plusDays(1).atTime(0, 5).atZone(TimeZones.KST).toInstant(), TradingBatchPhase.DONE);

        verify(errorReportPort, never()).reportError(any());
    }

    // 리포트가 끝나지 않은 채 자정을 넘기면 자동 재시도가 있다는 사실과 함께 1회만 알린다
    @Test
    void reconcile_afterMidnightWithUnfinishedReport_alertsOnce() {
        Instant at = DATE.plusDays(1).atTime(0, 5).atZone(TimeZones.KST).toInstant();
        reconcileAt(at, TradingBatchPhase.PLACED);
        scheduler.reconcile();

        verify(errorReportPort, times(1)).reportError(argThat(e -> e.getMessage().startsWith("[마감 리포트 미반영]")
                && e.getMessage().contains("자동으로 다시 리포트")));
    }
}
