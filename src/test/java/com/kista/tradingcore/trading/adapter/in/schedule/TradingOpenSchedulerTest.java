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
import com.kista.tradingcore.trading.domain.model.TradingBatchStep;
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
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.support.CronExpression;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;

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
    @Mock TaskScheduler taskScheduler;
    @Mock ScheduledFuture<Object> future;

    TradingOpenScheduler scheduler;
    MutableClock clock;
    Boolean lockedJobResult; // 락 서비스에 돌려준 성공 여부 — 실행되지 않았으면 null

    // 개장 예약 발화 전후를 한 테스트 안에서 오가도록 시각을 바꿀 수 있는 시계
    static final class MutableClock extends Clock {
        Instant now;

        MutableClock(Instant now) {
            this.now = now;
        }

        @Override public ZoneId getZone() { return TimeZones.KST; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    // 거래일 10-06(화)의 정규장 — KST 10-05(월) 22:30 ~ 10-06 05:00
    private static final LocalDate TRADE_DATE = LocalDate.of(2026, 10, 6);
    private static final Instant OPEN_AT = Instant.parse("2026-10-05T13:30:00Z");
    private static final Instant CLOSE_AT = Instant.parse("2026-10-05T20:00:00Z");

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
        clock = new MutableClock(Instant.parse("2026-10-05T13:00:00Z")); // KST 10-05(월) 22:00 — 개장 30분 전
        lenient().when(userProfilePort.findActiveUserIds()).thenReturn(ACTIVE_USER_IDS);
        scheduler = new TradingOpenScheduler(useCase, strategyPort, userProfilePort, schedulerLockService,
                contextFactory, jobRunner, heartbeatPort, closeScheduler,
                new TradingBatchSerialExecutor(), clock, calendar, errors, batchRunPort, taskScheduler);
        lenient().when(calendar.findSession(any())).thenReturn(Optional.of(new MarketSessionTimes(OPEN_AT, CLOSE_AT)));
        lenient().doReturn(future).when(taskScheduler).schedule(any(Runnable.class), any(Instant.class));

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

    // 예약을 등록하고 개장 시각(at)에 발화시킨다
    private void registerAndFireAt(Instant at) {
        scheduler.register(TRADE_DATE);
        ArgumentCaptor<Runnable> callback = ArgumentCaptor.forClass(Runnable.class);
        verify(taskScheduler).schedule(callback.capture(), eq(OPEN_AT));
        clock.now = at;
        callback.getValue().run();
    }

    private List<BatchContext> stubContexts() {
        Strategy infinite = mockStrategy(ACCOUNT_ID, StrategyType.INFINITE);
        Strategy privacy  = mockStrategy(ACCOUNT_ID, StrategyType.PRIVACY);
        TradingAccount account = mockAccount(ACCOUNT_ID);
        TradingUserProfile user = mockUser();
        List<BatchContext> contexts = List.of(
                new BatchContext(infinite, mockCycle(infinite.id()), account, user),
                new BatchContext(privacy, mockCycle(privacy.id()), account, user));
        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of(infinite, privacy));
        when(contextFactory.buildAll(List.of(infinite, privacy))).thenReturn(contexts);
        return contexts;
    }

    // ── 예약 등록 ──

    @Test
    void register_beforeOpen_reservesAtOpenAtWithoutRunning() {
        TradingBatchStep.Decision decision = scheduler.register(TRADE_DATE);

        assertThat(decision).isEqualTo(new TradingBatchStep.Decision.Reserve(OPEN_AT));
        verify(taskScheduler).schedule(any(Runnable.class), eq(OPEN_AT));
        verifyNoInteractions(useCase, schedulerLockService, closeScheduler);
    }

    @Test
    void register_sameOpenAtTwice_reservesOnce() {
        scheduler.register(TRADE_DATE);
        scheduler.register(TRADE_DATE);

        verify(taskScheduler, times(1)).schedule(any(Runnable.class), any(Instant.class));
    }

    @Test
    void register_openAtChanged_cancelsAndReservesAgain() {
        scheduler.register(TRADE_DATE);
        Instant moved = OPEN_AT.plus(Duration.ofHours(1)); // 캘린더 갱신으로 세션이 바뀐 경우
        when(calendar.findSession(TRADE_DATE)).thenReturn(Optional.of(new MarketSessionTimes(moved, CLOSE_AT)));

        scheduler.register(TRADE_DATE);

        verify(future).cancel(false);
        verify(taskScheduler).schedule(any(Runnable.class), eq(moved));
    }

    @Test
    void register_holiday_doesNotReserve() {
        when(calendar.findSession(TRADE_DATE)).thenReturn(Optional.empty());

        TradingBatchStep.Decision decision = scheduler.register(TRADE_DATE);

        assertThat(decision).isInstanceOf(TradingBatchStep.Decision.Skip.class);
        verifyNoInteractions(taskScheduler, useCase);
    }

    @Test
    void register_doneBatch_doesNotReserve() {
        // 수동 실행 등으로 이미 DONE이면 자동 실행은 건너뛴다
        when(batchRunPort.findPhase(TradingBatchJob.OPEN, TRADE_DATE)).thenReturn(Optional.of(TradingBatchPhase.DONE));

        assertThat(scheduler.register(TRADE_DATE)).isInstanceOf(TradingBatchStep.Decision.Skip.class);
        verifyNoInteractions(taskScheduler);
    }

    @Test
    void register_sessionLookupFails_reportsAndReturnsNull() {
        doThrow(new IllegalStateException("시장 세션 미적재")).when(calendar).findSession(TRADE_DATE);

        assertThat(scheduler.register(TRADE_DATE)).isNull();
        verify(errors).reportError(any());
        verifyNoInteractions(taskScheduler);
    }

    @Test
    void reconcile_sessionLookupFails_logsOnlyWithoutAlert() {
        // 같은 :05에 마감 reconcile이 같은 세션 조회 실패를 이미 알린다 — 개장 쪽은 로그만
        doThrow(new IllegalStateException("시장 세션 미적재")).when(calendar).findSession(any());

        scheduler.reconcile();

        verifyNoInteractions(errors, taskScheduler);
    }

    @Test
    void reconcile_registersTodayAndTomorrow() {
        scheduler.reconcile();

        verify(calendar).findSession(LocalDate.of(2026, 10, 5));
        verify(calendar).findSession(TRADE_DATE);
    }

    // ── 예약 발화 ──

    @Test
    void callback_atOpen_schedulesCloseAndPlacesOpenWithTradeDate() throws InterruptedException {
        List<BatchContext> contexts = stubContexts();

        registerAndFireAt(OPEN_AT);

        verify(closeScheduler).schedule(TRADE_DATE);
        verify(schedulerLockService).tryRunJob(eq("trading-open"), eq(Duration.ofHours(2)), any());
        verify(useCase).placeOpen(contexts, TRADE_DATE);
        verify(heartbeatPort).pingOpen();
    }

    @Test
    void callback_noActiveStrategies_placesOpenWithEmptyList() throws InterruptedException {
        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of());
        when(contextFactory.buildAll(List.of())).thenReturn(List.of());

        registerAndFireAt(OPEN_AT);

        verify(useCase).placeOpen(List.of(), TRADE_DATE);
        verify(heartbeatPort).pingOpen();
    }

    @Test
    void callback_firedSlightlyEarly_reservesAgainWithoutRunning() {
        registerAndFireAt(OPEN_AT.minusMillis(300));

        verify(taskScheduler).schedule(any(Runnable.class), eq(OPEN_AT.minusMillis(300).plusSeconds(1)));
        verify(closeScheduler).schedule(TRADE_DATE);
        verifyNoInteractions(useCase, schedulerLockService);
    }

    @Test
    void callback_pastWindow_alertsMissedWithoutRunning() {
        registerAndFireAt(CLOSE_AT.minus(Duration.ofMinutes(30))); // 마감 30분 전 = 거래일 04:30 KST

        ArgumentCaptor<Exception> captor = ArgumentCaptor.forClass(Exception.class);
        verify(errors).reportError(captor.capture());
        assertThat(captor.getValue().getMessage()).isEqualTo("[개장 재개 누락] 거래일 또는 시각 경과 — " + TRADE_DATE);
        verifyNoInteractions(useCase, schedulerLockService);
    }

    @Test
    void callback_doneBeforeFire_skips() {
        scheduler.register(TRADE_DATE);
        ArgumentCaptor<Runnable> callback = ArgumentCaptor.forClass(Runnable.class);
        verify(taskScheduler).schedule(callback.capture(), eq(OPEN_AT));
        when(batchRunPort.findPhase(TradingBatchJob.OPEN, TRADE_DATE)).thenReturn(Optional.of(TradingBatchPhase.DONE)); // 그사이 수동 실행 완료
        clock.now = OPEN_AT;

        callback.getValue().run();

        verify(closeScheduler).schedule(TRADE_DATE);
        verifyNoInteractions(useCase, schedulerLockService, errors);
    }

    @Test
    void callback_lockNotAcquired_notDone_alertsMissedButSchedulesClose() throws InterruptedException {
        doReturn(false).when(schedulerLockService).tryRunJob(any(), any(), any());

        registerAndFireAt(OPEN_AT);

        // 개장 전 수동 실행이 실패해 락이 TTL까지 남은 경우 등 — 자동 개장이 알림 없이 빠지지 않게 알린다
        verifyNoInteractions(strategyPort, contextFactory, useCase, events, heartbeatPort);
        verify(closeScheduler).schedule(TRADE_DATE);
        ArgumentCaptor<Exception> captor = ArgumentCaptor.forClass(Exception.class);
        verify(errors).reportError(captor.capture());
        assertThat(captor.getValue().getMessage()).isEqualTo("[개장 예약 누락] 락 획득 실패 — 거래일 " + TRADE_DATE);
    }

    @Test
    void callback_lockNotAcquired_doneMeanwhile_noAlert() throws InterruptedException {
        // 판정 때는 미완료였다가 락을 기다리는 사이 다른 실행이 DONE을 남긴 경우 — 빠진 게 아니라 알리지 않는다
        when(batchRunPort.findPhase(TradingBatchJob.OPEN, TRADE_DATE))
                .thenReturn(Optional.empty(), Optional.empty(), Optional.of(TradingBatchPhase.DONE));
        doReturn(false).when(schedulerLockService).tryRunJob(any(), any(), any());

        registerAndFireAt(OPEN_AT);

        verify(closeScheduler).schedule(TRADE_DATE);
        verifyNoInteractions(useCase, errors);
    }

    @Test
    void callback_placeOpenFails_publishesFailedLifecycleEventWithoutHeartbeat() throws InterruptedException {
        stubContexts();
        doThrow(new RuntimeException("Toss API 오류")).when(useCase).placeOpen(any(), any());

        registerAndFireAt(OPEN_AT);

        // notify 직접 호출 대신 FAILED 생명주기 이벤트 발행 — 이벤트는 예외 identity가 아닌 message만 담는다
        ArgumentCaptor<SchedulerLifecycleEvent> captor = ArgumentCaptor.forClass(SchedulerLifecycleEvent.class);
        verify(events).publishEvent(captor.capture());
        assertThat(lockedJobResult).isFalse(); // 락을 2시간 쥐면 수동 재실행이 막힌다
        assertThat(captor.getValue().phase()).isEqualTo(SchedulerLifecycleEvent.Phase.FAILED);
        assertThat(captor.getValue().errorMessage()).isEqualTo("Toss API 오류");
        verify(heartbeatPort, never()).pingOpen(); // 실패한 배치는 완료 신호를 보내지 않는다 — dead-man's switch가 감지
    }

    @Test
    void callback_interrupted_restoresInterruptFlagAndReports() throws InterruptedException {
        stubContexts();
        doAnswer(invocation -> {
            Thread.currentThread().interrupt();
            throw new InterruptedException("interrupted");
        }).when(useCase).placeOpen(anyList(), any());

        registerAndFireAt(OPEN_AT);

        assertThat(Thread.interrupted()).isTrue(); // 플래그 복원 확인 후 초기화
        verify(errors).reportError(any());
        verify(heartbeatPort, never()).pingOpen();
    }

    // ── 수동·재개 ──

    @Test
    void runNow_insideOpenWindow_placesForThatTradeDate() throws InterruptedException {
        clock.now = OPEN_AT.plus(Duration.ofMinutes(5)); // KST 10-05(월) 22:35 — 거래일 10-06 개장 창 안
        when(calendar.findSession(TRADE_DATE.minusDays(1))).thenReturn(Optional.empty()); // KST 월요일 = 미국 일요일
        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of());
        when(contextFactory.buildAll(any())).thenReturn(List.of());
        lenient().when(batchRunPort.findPhase(any(), any())).thenReturn(Optional.of(TradingBatchPhase.DONE)); // 완료된 날도 다시 접수한다

        scheduler.runNow();

        verify(useCase).placeOpen(List.of(), TRADE_DATE);
        verifyNoInteractions(taskScheduler, closeScheduler, errors);
    }

    @Test
    void runNow_outsideOpenWindow_alertsWithoutPlacing() throws InterruptedException {
        // KST 10-05(월) 22:00 — 거래일 10-06 개장(22:30) 전, 10-05는 휴장(미국 일요일)
        when(calendar.findSession(TRADE_DATE.minusDays(1))).thenReturn(Optional.empty());

        scheduler.runNow();

        verify(useCase, never()).placeOpen(any(), any());
        verify(errors).reportError(any());
        verifyNoInteractions(taskScheduler, schedulerLockService); // 거절이 락을 TTL까지 쥐면 뒤이은 자동 개장이 막힌다
    }

    @Test
    void runNow_afterTradeDateCutoffWhileSessionStillOpen_doesNotPlaceNextDay() throws InterruptedException {
        // 비DST 화 04:40 KST — 미국 월 세션은 06:00까지 열려 있지만 개장 창(04:30까지)은 지났다. 옛 동작은 내일 거래일 주문을 지금 장에 냈다
        LocalDate tue = LocalDate.of(2026, 12, 22);
        clock.now = java.time.ZonedDateTime.of(2026, 12, 22, 4, 40, 0, 0, TimeZones.KST).toInstant();
        when(calendar.findSession(tue)).thenReturn(Optional.of(new MarketSessionTimes(
                Instant.parse("2026-12-21T14:30:00Z"), Instant.parse("2026-12-21T21:00:00Z"))));
        when(calendar.findSession(tue.plusDays(1))).thenReturn(Optional.of(new MarketSessionTimes(
                Instant.parse("2026-12-22T14:30:00Z"), Instant.parse("2026-12-22T21:00:00Z"))));

        scheduler.runNow();

        verify(useCase, never()).placeOpen(any(), any());
        verify(errors).reportError(any());
    }

    @Test
    void runNow_afterMidnight_placesForToday() throws InterruptedException {
        // KST 10-06(화) 01:00 — 월요일 밤에 열린 장의 거래일은 오늘(10-06)이다
        clock.now = Instant.parse("2026-10-05T16:00:00Z");
        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of());
        when(contextFactory.buildAll(any())).thenReturn(List.of());

        scheduler.runNow();

        verify(useCase).placeOpen(List.of(), TRADE_DATE);
    }

    @Test
    void runNow_earlyCloseDay_windowEndsThirtyMinutesBeforeActualClose() throws InterruptedException {
        // 비DST 조기 마감 — 마감 03:00 KST라 창은 02:30에 닫힌다(04:30이 아니다)
        LocalDate tradeDate = LocalDate.of(2026, 11, 28);
        when(calendar.findSession(tradeDate)).thenReturn(Optional.of(new MarketSessionTimes(
                Instant.parse("2026-11-27T14:30:00Z"), Instant.parse("2026-11-27T18:00:00Z"))));
        when(calendar.findSession(tradeDate.plusDays(1))).thenReturn(Optional.empty());
        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of());
        when(contextFactory.buildAll(any())).thenReturn(List.of());

        clock.now = Instant.parse("2026-11-27T17:29:00Z"); // 02:29 KST
        scheduler.runNow();
        verify(useCase).placeOpen(List.of(), tradeDate);

        clock.now = Instant.parse("2026-11-27T17:30:00Z"); // 02:30 KST
        scheduler.runNow();
        verify(useCase, times(1)).placeOpen(any(), any());
        verify(errors).reportError(any());
    }

    @Test
    void runNow_sessionLookupFails_alertsWithoutTakingLock() throws InterruptedException {
        when(calendar.findSession(any())).thenThrow(new IllegalStateException("시장 세션 미적재"));

        scheduler.runNow();

        verify(errors).reportError(any());
        verifyNoInteractions(useCase, schedulerLockService);
    }

    // 개장 전(setUp 시각 22:00) 실행은 DONE을 남겨 그날 자동 개장을 건너뛰게 하므로 접수하지 않는다
    @Test
    void runNow_창_밖이나_휴장이면_접수하지_않고_관리자에게_알린다() throws InterruptedException {
        scheduler.runNow();
        when(calendar.findSession(any())).thenReturn(Optional.empty());
        scheduler.runNow();

        verifyNoInteractions(useCase, schedulerLockService); // 락을 잡지 않아 자동 개장을 막지 않는다
        verify(errors, times(2)).reportError(argThat(e -> e.getMessage().contains("[개장 접수 불가]")));
    }

    // 자동 개장이 성공하면 락이 TTL까지 남는다 — 202만 받은 관리자가 실행되지 않은 것을 알 수 있어야 한다
    @Test
    void runNow_락을_얻지_못하면_관리자에게_알린다() throws InterruptedException {
        doReturn(false).when(schedulerLockService).tryRunJob(any(), any(), any());
        clock.now = OPEN_AT;

        scheduler.runNow();

        verifyNoInteractions(useCase);
        verify(errors).reportError(argThat(e -> e.getMessage().contains("[개장 접수 불가] 이미 실행 중")));
    }

    @Test
    void resume_takesOverOpenLock_runsOpenBatch() throws InterruptedException {
        clock.now = OPEN_AT.plus(Duration.ofMinutes(5));
        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of());
        when(contextFactory.buildAll(any())).thenReturn(List.of());

        scheduler.resume(TRADE_DATE);

        verify(schedulerLockService).takeOverJob(eq("trading-open"), eq(Duration.ofHours(2)), any());
        verify(useCase).placeOpen(List.of(), TRADE_DATE);
        verify(heartbeatPort).pingOpen();
    }

    @Test
    void resume_windowPassedWhileWaitingForLock_alertsAndDoesNotPlace() throws InterruptedException {
        clock.now = CLOSE_AT; // 락을 잡는 사이 창이 지난 경우 — 실행 직전 재판정
        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of());
        when(contextFactory.buildAll(any())).thenReturn(List.of());

        scheduler.resume(TRADE_DATE);

        verify(useCase, never()).placeOpen(any(), any());
        verify(errors).reportError(any());
        verify(heartbeatPort, never()).pingOpen();
    }

    // 22:35 하트비트 슬롯 — clock은 KST 2026-10-05(월), 다음 거래일은 10-06

    @Test
    void runNow_실패하면_락에_실패를_전달한다() throws InterruptedException {
        when(contextFactory.buildAll(any())).thenThrow(new IllegalStateException("DB 오류"));
        clock.now = OPEN_AT;

        scheduler.runNow();

        assertThat(lockedJobResult).isFalse();
    }

    @Test
    void resume_실패하면_락에_실패를_전달한다() throws InterruptedException {
        when(contextFactory.buildAll(any())).thenThrow(new IllegalStateException("DB 오류"));

        scheduler.resume(TRADE_DATE);

        assertThat(lockedJobResult).isFalse();
    }

    @Test
    void heartbeatSlot_holidayWithoutSession_pingsOpen() {
        when(calendar.findSession(TRADE_DATE)).thenReturn(Optional.empty());

        scheduler.pingHeartbeatSlot();

        verify(heartbeatPort).pingOpen();
        verify(heartbeatPort, never()).pingClose();
    }

    @Test
    void heartbeatSlot_tradingDayBatchStillPending_doesNotPing() {
        // 개장을 기다리는 배치는 완료 핑이 대신 간다 — 실패한 배치를 슬롯 핑이 덮으면 안 된다
        when(batchRunPort.findPhase(TradingBatchJob.OPEN, TRADE_DATE)).thenReturn(Optional.of(TradingBatchPhase.STARTED));

        scheduler.pingHeartbeatSlot();

        verifyNoInteractions(heartbeatPort);
    }

    @Test
    void heartbeatSlot_tradingDayBatchDoneEarly_pingsOpen() {
        // DST 개장(22:30)에 대상 없음 등으로 바로 끝난 배치는 슬롯(22:30) 몫으로 세지 않을 수 있다 — 슬롯 뒤에 다시 핑
        when(batchRunPort.findPhase(TradingBatchJob.OPEN, TRADE_DATE)).thenReturn(Optional.of(TradingBatchPhase.DONE));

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
}
