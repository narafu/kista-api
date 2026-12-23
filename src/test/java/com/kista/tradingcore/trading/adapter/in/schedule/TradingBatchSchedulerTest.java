package com.kista.tradingcore.trading.adapter.in.schedule;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.platform.scheduling.SchedulerJobRunner;
import com.kista.shared.platform.scheduling.SchedulerLifecycleEvent;
import com.kista.shared.platform.scheduling.SchedulerLockService;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.domain.model.MarketSessionTimes;
import com.kista.tradingcore.support.TradingFixtures;
import com.kista.tradingcore.trading.application.port.output.HeartbeatPort;
import com.kista.tradingcore.trading.application.port.output.StrategyPort;
import com.kista.tradingcore.trading.application.port.output.TradingBatchRunPort;
import com.kista.tradingcore.trading.application.port.output.TradingErrorReportPort;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.trading.application.service.TradingExecutionFacade;
import com.kista.tradingcore.trading.domain.model.BatchContext;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.StrategyStatus;
import com.kista.tradingcore.trading.domain.model.TradingBatchJob;
import com.kista.tradingcore.trading.domain.model.TradingBatchPhase;
import com.kista.tradingcore.trading.domain.model.UnreportedDay;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.NullSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.support.CronExpression;

import com.kista.tradingcore.trading.domain.model.ManualRunCheck;
import com.kista.tradingcore.trading.domain.model.ManualRunCheck.RejectReason;
import com.kista.tradingcore.trading.domain.model.TradingBatchStep;
import org.jspecify.annotations.Nullable;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;

import static com.kista.tradingcore.support.TradingFixtures.aStrategy;
import static com.kista.tradingcore.support.TradingFixtures.aStrategyCycle;
import static com.kista.tradingcore.trading.domain.model.TradingBatchPhase.DONE;
import static com.kista.tradingcore.trading.domain.model.TradingBatchPhase.PLACED;
import static com.kista.tradingcore.trading.domain.model.TradingBatchPhase.PLACING;
import static com.kista.tradingcore.trading.domain.model.TradingBatchPhase.PLANNED;
import static com.kista.tradingcore.trading.domain.model.TradingBatchPhase.STARTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

// 예약·락·알림·핑·실행 순서만 본다 — 언제 무엇을 할지(창 경계·단계별 판정)는 TradingBatchStepTest의 표가 고정한다
@ExtendWith(MockitoExtension.class)
class TradingBatchSchedulerTest {

    // 거래일 10-06(화)·10-07(수) 정규장 — DST라 KST 전날 22:30 ~ 당일 05:00. 그 밖의 날은 휴장
    private static final LocalDate MON = LocalDate.of(2026, 10, 5);
    private static final LocalDate TUE = LocalDate.of(2026, 10, 6);
    private static final LocalDate WED = LocalDate.of(2026, 10, 7);
    private static final Instant OPEN_AT = kst(MON, 22, 30);
    private static final Instant CLOSE_AT = kst(TUE, 5, 0);
    private static final Instant ORDER_AT = kst(TUE, 4, 30);
    private static final Instant REPORT_AT = kst(TUE, 5, 20);
    private static final Instant RETRY_FROM = kst(TUE, 5, 40); // 보류 리포트 매시 재시도가 허용되는 시점

    private static final UUID USER_ID = UUID.randomUUID();
    private static final List<UUID> ACTIVE_USER_IDS = List.of(USER_ID); // 활성 사용자 id — 전략 조회에 그대로 전달돼야 한다

    // 접수 두 단계 — 같은 골격을 단계 인자로 함께 검증한다
    enum Placement {
        OPEN(TradingBatchJob.OPEN, OPEN_AT, "개장"),
        CLOSE(TradingBatchJob.CLOSE, ORDER_AT, "마감");

        final TradingBatchJob job;
        final Instant fireAt;
        final String label;

        Placement(TradingBatchJob job, Instant fireAt, String label) {
            this.job = job;
            this.fireAt = fireAt;
            this.label = label;
        }
    }

    private record Booking(Instant at, Runnable task, ScheduledFuture<?> future) {}

    private record PhaseKey(TradingBatchJob job, LocalDate tradeDate) {}

    @Mock TradingExecutionFacade useCase;
    @Mock StrategyPort strategyPort;
    @Mock TradingUserProfilePort userProfilePort;
    @Mock SchedulerLockService locks;
    @Mock BatchContextFactory contextFactory;
    @Mock ApplicationEventPublisher events;
    @Mock HeartbeatPort heartbeat;
    @Mock TradingErrorReportPort errors;
    @Mock MarketCalendarPort calendar;
    @Mock TradingBatchRunPort batchRunPort;
    @Mock TaskScheduler taskScheduler;

    private final Map<LocalDate, MarketSessionTimes> sessions = new HashMap<>();
    private final Map<PhaseKey, TradingBatchPhase> phases = new HashMap<>();
    private final List<Booking> bookings = new ArrayList<>(); // TaskScheduler에 등록된 순서
    private final MockEnvironment environment = new MockEnvironment();
    private final MutableClock clock = new MutableClock();
    private Boolean lockedJobResult; // 접수 락 서비스에 돌려준 성공 여부(false면 락이 풀린다) — 실행되지 않았으면 null
    private TradingBatchScheduler scheduler;

    private static final class MutableClock extends Clock {
        Instant now = kst(MON, 22, 0);

        @Override public ZoneId getZone() { return TimeZones.KST; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private static Instant kst(LocalDate date, int hour, int minute) {
        return date.atTime(hour, minute).atZone(TimeZones.KST).toInstant();
    }

    @BeforeEach
    void setUp() throws InterruptedException {
        sessions.put(TUE, new MarketSessionTimes(OPEN_AT, CLOSE_AT));
        sessions.put(WED, new MarketSessionTimes(kst(TUE, 22, 30), kst(WED, 5, 0)));
        // SchedulerJobRunner는 실제 인스턴스 — 실행 골격(인터럽트·예외 처리)까지 검증
        scheduler = new TradingBatchScheduler(useCase, strategyPort, userProfilePort, locks, contextFactory, new SchedulerJobRunner(events),
                heartbeat, errors, clock, calendar, batchRunPort, taskScheduler, new TradingBatchSerialExecutor(), environment);
        lenient().when(userProfilePort.findActiveUserIds()).thenReturn(ACTIVE_USER_IDS);
        lenient().when(calendar.findSession(any())).thenAnswer(inv -> Optional.ofNullable(sessions.get(inv.<LocalDate>getArgument(0))));
        lenient().when(batchRunPort.findPhase(any(), any())).thenAnswer(inv -> Optional.ofNullable(phases.get(new PhaseKey(inv.getArgument(0), inv.getArgument(1)))));
        lenient().doAnswer(inv -> {
            ScheduledFuture<?> future = mock(ScheduledFuture.class);
            bookings.add(new Booking(inv.getArgument(1), inv.getArgument(0), future));
            return future;
        }).when(taskScheduler).schedule(any(Runnable.class), any(Instant.class));
        // 락은 얻은 것으로 보고 바로 실행한다
        lenient().when(locks.tryRunJob(any(), any(), any())).thenAnswer(inv -> runLocked(inv.getArgument(2)));
        lenient().when(locks.takeOverJob(any(), any(), any())).thenAnswer(inv -> runLocked(inv.getArgument(2)));
        lenient().when(locks.tryRun(any(), any(), any())).thenAnswer(inv -> runTask(inv.getArgument(2)));
        lenient().when(locks.takeOver(any(), any(), any())).thenAnswer(inv -> runTask(inv.getArgument(2)));
    }

    private boolean runLocked(SchedulerLockService.LockedJob job) throws InterruptedException {
        lockedJobResult = job.run();
        return true;
    }

    private static boolean runTask(SchedulerLockService.LockedTask task) throws InterruptedException {
        task.run();
        return true;
    }

    private void phase(TradingBatchJob job, LocalDate tradeDate, TradingBatchPhase phase) {
        phases.put(new PhaseKey(job, tradeDate), phase);
    }

    // at에 등록된 마지막 예약을 꺼낸다
    private Booking booked(Instant at) {
        return bookings.stream().filter(b -> b.at().equals(at)).reduce((_, last) -> last).orElseThrow(() -> new AssertionError("예약 없음: " + at + " " + bookings));
    }

    private List<Instant> bookedTimes() {
        return bookings.stream().map(Booking::at).toList();
    }

    // 개장 전에 화요일 세 단계를 예약해 두고 fireAt 예약을 now에 발화시킨다
    private void bookAndFire(Instant fireAt, Instant now) {
        scheduler.reconcile();
        clock.now = now;
        booked(fireAt).task().run();
    }

    private void bookAndFire(Placement placement) {
        bookAndFire(placement.fireAt, placement.fireAt);
    }

    private void runNow(Placement placement) throws InterruptedException {
        if (placement == Placement.OPEN) scheduler.runOpenNow();
        else scheduler.runCloseNow();
    }

    private void verifyPlaced(Placement placement) throws InterruptedException {
        if (placement == Placement.OPEN) verify(useCase).placeOpen(List.of(), TUE);
        else verify(useCase).executeBatchNow(List.of(), TUE);
    }

    private void placingThrows(Placement placement, Throwable failure) throws InterruptedException {
        if (placement == Placement.OPEN) doThrow(failure).when(useCase).placeOpen(any(), any());
        else doThrow(failure).when(useCase).executeBatchNow(any(), any());
    }

    // 마감 접수가 끝나면 체크포인트가 그 단계로 바뀐다
    private void closePlacementEndsWith(TradingBatchPhase phase) throws InterruptedException {
        doAnswer(_ -> {
            phase(TradingBatchJob.CLOSE, TUE, phase);
            return null;
        }).when(useCase).executeBatchNow(any(), any());
    }

    private List<String> alerts() {
        ArgumentCaptor<Exception> captor = ArgumentCaptor.forClass(Exception.class);
        verify(errors, atLeast(0)).reportError(captor.capture());
        return captor.getAllValues().stream().map(Throwable::getMessage).toList();
    }

    // ── 예약 ──

    @Test
    void reconcile_registersTodayAndTomorrow() throws InterruptedException {
        clock.now = kst(TUE, 0, 5); // 오늘(화) 개장 창은 이미 열려 있다

        scheduler.reconcile();

        // 매시 보정은 접수를 실행하지 않는다 — 실패한 개장의 자동 재실행도, 돌고 있는 배치의 가짜 중단 경고도 없다
        assertThat(bookedTimes()).containsExactlyInAnyOrder(ORDER_AT, REPORT_AT, kst(TUE, 22, 30), kst(WED, 4, 30), kst(WED, 5, 20));
        verifyNoInteractions(useCase, locks, errors);
    }

    @Test
    void reconcile_중단된_접수의_창_안이어도_실행하거나_경고하지_않는다() {
        phase(TradingBatchJob.OPEN, TUE, PLACING);
        clock.now = kst(TUE, 1, 5);
        scheduler.reconcile();
        phase(TradingBatchJob.CLOSE, TUE, PLACING);
        clock.now = kst(TUE, 4, 35);
        scheduler.reconcile();

        verifyNoInteractions(useCase, locks, errors);
    }

    @Test
    void reconcile_sameTimeTwice_reservesOnce() {
        scheduler.reconcile();
        scheduler.reconcile();

        assertThat(bookedTimes()).containsExactlyInAnyOrder(OPEN_AT, ORDER_AT, REPORT_AT);
    }

    @Test
    void reconcile_sessionChanged_cancelsAndReservesAgain() {
        scheduler.reconcile();
        List<Booking> before = List.copyOf(bookings);
        sessions.put(TUE, new MarketSessionTimes(OPEN_AT.plusSeconds(3600), kst(TUE, 2, 0))); // 캘린더 갱신

        scheduler.reconcile();

        assertThat(before).allSatisfy(b -> verify(b.future()).cancel(false));
        assertThat(bookedTimes().subList(3, 6)).containsExactlyInAnyOrder(kst(MON, 23, 30), kst(TUE, 1, 30), kst(TUE, 2, 20));
        verifyNoInteractions(errors);
    }

    @Test
    void reconcile_firedReservation_isNotTouched() {
        scheduler.reconcile();
        Booking open = booked(OPEN_AT);
        clock.now = OPEN_AT.plusSeconds(1); // 발화해 실행 중
        sessions.put(TUE, new MarketSessionTimes(OPEN_AT.plusSeconds(3600), CLOSE_AT));

        scheduler.reconcile();

        verify(open.future(), never()).cancel(anyBoolean());
        assertThat(bookedTimes()).doesNotContain(OPEN_AT.plusSeconds(3600));
    }

    // 표는 예약 시각 1분 전부터 Run이다 — 보정은 실행하지 않으므로 여기서 예약을 취소하면 그날 마감 접수가 빠진다
    @Test
    void reconcile_justBeforeFireTime_keepsReservation() {
        scheduler.reconcile();
        clock.now = ORDER_AT.minusSeconds(30);

        scheduler.reconcile();

        verify(booked(ORDER_AT).future(), never()).cancel(anyBoolean());
    }

    @Test
    void reconcile_placementFinished_cancelsPendingReservation() {
        scheduler.reconcile();
        clock.now = kst(TUE, 3, 45); // 수동 마감 접수가 끝난 뒤
        phase(TradingBatchJob.CLOSE, TUE, PLACED);

        scheduler.reconcile();

        verify(booked(ORDER_AT).future()).cancel(false);
        verify(booked(REPORT_AT).future(), never()).cancel(anyBoolean());
    }

    @Test
    void reconcile_sessionLookupFails_alertsOnlyFromClose() {
        doThrow(new IllegalStateException("시장 세션 미적재")).when(calendar).findSession(any());

        scheduler.reconcile();

        // 같은 원인을 단계마다 알리지 않는다 — 개장·리포트 예약 실패는 로그만
        assertThat(alerts()).containsExactly("마감 예약 실패 (거래일 " + MON + ")", "마감 예약 실패 (거래일 " + TUE + ")",
                "마감 리포트 재시도 예약 실패 (거래일 " + MON + ")");
    }

    @Test
    void reconcile_rejectedRegistration_alerts() {
        doThrow(new IllegalStateException("rejected")).when(taskScheduler).schedule(any(Runnable.class), any(Instant.class));

        scheduler.reconcile();

        assertThat(alerts()).containsExactly("마감 예약 실패 (거래일 " + TUE + ")");
    }

    // ── 예약 발화: 접수 ──

    @Test
    void fire_open_placesWithContextsAndPings() throws InterruptedException {
        Strategy infinite = aStrategy().build();
        List<BatchContext> contexts = List.of(context(infinite));
        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of(infinite));
        when(contextFactory.buildAll(List.of(infinite))).thenReturn(contexts);

        bookAndFire(Placement.OPEN);

        verify(locks).tryRunJob(eq("trading-open"), eq(Duration.ofHours(2)), any());
        verify(useCase).placeOpen(contexts, TUE);
        verify(heartbeat).pingOpen();
        assertThat(lockedJobResult).isTrue(); // 성공은 TTL까지 락 유지
        assertThat(alerts()).isEmpty();
    }

    @Test
    void fire_open_alignsCloseReservationFirst() throws InterruptedException {
        scheduler.reconcile();
        sessions.put(TUE, new MarketSessionTimes(OPEN_AT, kst(TUE, 2, 0))); // 예약 뒤 조기 마감으로 바뀐 날
        clock.now = OPEN_AT;
        doReturn(false).when(locks).tryRunJob(any(), any(), any()); // 개장이 돌지 못해도 마감 예약은 맞춘다

        booked(OPEN_AT).task().run();

        assertThat(bookedTimes()).contains(kst(TUE, 1, 30), kst(TUE, 2, 20));
        InOrder order = inOrder(taskScheduler, locks); // 개장이 직렬 실행을 기다려도 밀리지 않게 락보다 먼저 맞춘다
        order.verify(taskScheduler).schedule(any(Runnable.class), eq(kst(TUE, 1, 30)));
        order.verify(locks).tryRunJob(eq("trading-open"), any(), any());
    }

    @Test
    void fire_open_closeTimeAlreadyPassed_alertsMissedClose() {
        scheduler.reconcile();
        sessions.put(TUE, new MarketSessionTimes(OPEN_AT, OPEN_AT.plusSeconds(60))); // 마감 접수 창이 이미 지난 세션으로 바뀐 경우
        clock.now = OPEN_AT;

        booked(OPEN_AT).task().run();

        assertThat(alerts()).contains("[마감 예약 누락] 예약 시각 경과 — 거래일 " + TUE);
    }

    @Test
    void fire_close_runsActiveAndReportablePausedStrategies_activeWinsOnDuplicate() throws InterruptedException {
        Strategy active = aStrategy().build();
        Strategy pausedOnly = aStrategy().status(StrategyStatus.PAUSED).ticker(StrategyTicker.TQQQ).build();
        Strategy pausedDuplicate = active.withStatus(StrategyStatus.PAUSED); // 두 쿼리 사이 정지된 같은 전략
        List<BatchContext> contexts = List.of(context(active), context(pausedOnly));
        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of(active));
        when(strategyPort.findNotActiveWithReportableOrders(TUE, ACTIVE_USER_IDS)).thenReturn(List.of(pausedDuplicate, pausedOnly));
        when(contextFactory.buildAll(List.of(active, pausedOnly))).thenReturn(contexts);

        bookAndFire(Placement.CLOSE);

        verify(locks).tryRunJob(eq("trading-close"), eq(Duration.ofHours(3)), any());
        verify(useCase).executeBatchNow(contexts, TUE);
        assertThat(lockedJobResult).isTrue();
    }

    @ParameterizedTest
    @EnumSource(Placement.class)
    void fire_noActiveStrategies_runsWithEmptyList(Placement placement) throws InterruptedException {
        bookAndFire(placement);

        verifyPlaced(placement);
    }

    @Test
    void afterClosePlacement_phaseDone_pings() throws InterruptedException {
        closePlacementEndsWith(DONE); // 리포트할 게 없어 접수 단계에서 끝난 날

        bookAndFire(Placement.CLOSE);

        verify(heartbeat).pingClose();
    }

    @Test
    void afterClosePlacement_phasePlaced_doesNotPingAndRegistersReport() throws InterruptedException {
        closePlacementEndsWith(PLACED);
        clock.now = kst(TUE, 4, 40); // 예약 없이 수동으로만 실행한 날

        scheduler.runCloseNow();

        verify(heartbeat, never()).pingClose(); // 리포트 완료 핑이 대신한다
        assertThat(bookedTimes()).containsExactly(REPORT_AT);
    }

    @Test
    void fire_firedSlightlyEarly_reservesAgainWithoutRunning() {
        bookAndFire(OPEN_AT, OPEN_AT.minusMillis(300));

        assertThat(bookedTimes()).endsWith(OPEN_AT.minusMillis(300).plusSeconds(1)); // 최소 1초 뒤
        verifyNoInteractions(useCase, locks, errors);
    }

    @ParameterizedTest
    @EnumSource(Placement.class)
    void fire_pastWindow_alertsMissedWithoutLock(Placement placement) {
        Instant end = placement == Placement.OPEN ? ORDER_AT : CLOSE_AT.minus(Duration.ofMinutes(10));

        bookAndFire(placement.fireAt, end);

        assertThat(alerts()).contains(placement == Placement.OPEN
                ? "[개장 재개 누락] 거래일 또는 시각 경과 — " + TUE
                : "[마감 접수 불가] 접수 창 밖 또는 거래일 경과 — " + TUE + ", 시각 " + end);
        verifyNoInteractions(useCase, locks, heartbeat);
    }

    @ParameterizedTest
    @EnumSource(Placement.class)
    void fire_sessionLookupFails_alertsWithoutLock(Placement placement) {
        scheduler.reconcile();
        clock.now = placement.fireAt;
        doThrow(new IllegalStateException("시장 세션 미적재")).when(calendar).findSession(any());

        booked(placement.fireAt).task().run();

        assertThat(alerts()).anyMatch(a -> a.startsWith(placement.label + " 세션 조회 실패"));
        verifyNoInteractions(useCase, locks);
    }

    @ParameterizedTest
    @EnumSource(Placement.class)
    void fire_lockNotAcquired_notFinished_alertsMissed(Placement placement) throws InterruptedException {
        doReturn(false).when(locks).tryRunJob(any(), any(), any());

        bookAndFire(placement);

        assertThat(alerts()).containsExactly("[" + placement.label + " 예약 누락] 락 획득 실패 — 거래일 " + TUE);
        verifyNoInteractions(strategyPort, contextFactory, useCase, events, heartbeat);
    }

    @ParameterizedTest
    @EnumSource(Placement.class)
    void fire_lockNotAcquired_finishedMeanwhile_noAlert(Placement placement) throws InterruptedException {
        // 수동 접수가 성공하면 락이 TTL까지 남는다 — 접수가 끝난 날은 누락이 아니다
        doAnswer(_ -> {
            phase(placement.job, TUE, placement == Placement.OPEN ? DONE : PLACED);
            return false;
        }).when(locks).tryRunJob(any(), any(), any());

        bookAndFire(placement);

        verifyNoInteractions(useCase, errors);
    }

    @ParameterizedTest
    @EnumSource(Placement.class)
    void fire_windowPassedWhileWaitingForLock_alertsAndDoesNotPlace(Placement placement) throws InterruptedException {
        doAnswer(inv -> {
            clock.now = CLOSE_AT; // 락을 잡는 사이 창이 지난 경우 — 실행 직전 재판정
            return runLocked(inv.getArgument(2));
        }).when(locks).tryRunJob(any(), any(), any());

        bookAndFire(placement);

        verifyNoInteractions(useCase, heartbeat);
        assertThat(lockedJobResult).isFalse();
        assertThat(alerts()).hasSize(1);
        verify(events).publishEvent(any(SchedulerLifecycleEvent.class)); // 잡 실패로도 알린다
    }

    @ParameterizedTest
    @EnumSource(Placement.class)
    void fire_finishedWhileWaitingForLock_doesNotPlaceAgain(Placement placement) throws InterruptedException {
        doAnswer(inv -> {
            phase(placement.job, TUE, placement == Placement.OPEN ? DONE : PLACED);
            return runLocked(inv.getArgument(2));
        }).when(locks).tryRunJob(any(), any(), any());

        bookAndFire(placement);

        verifyNoInteractions(useCase, errors);
    }

    @ParameterizedTest
    @EnumSource(Placement.class)
    void fire_placementFails_publishesFailedEventAndFreesLock(Placement placement) throws InterruptedException {
        placingThrows(placement, new RuntimeException("Toss API 오류"));

        bookAndFire(placement);

        // notify 직접 호출 대신 FAILED 생명주기 이벤트 발행 — 이벤트는 예외 identity가 아닌 message만 담는다
        ArgumentCaptor<SchedulerLifecycleEvent> captor = ArgumentCaptor.forClass(SchedulerLifecycleEvent.class);
        verify(events).publishEvent(captor.capture());
        assertThat(captor.getValue().phase()).isEqualTo(SchedulerLifecycleEvent.Phase.FAILED);
        assertThat(captor.getValue().errorMessage()).isEqualTo("Toss API 오류");
        assertThat(lockedJobResult).isFalse(); // 락을 TTL까지 쥐면 수동 재실행이 막힌다
        assertThat(alerts()).isEmpty();        // 락 획득 실패로 잘못 알리지 않는다
        verifyNoInteractions(heartbeat);       // 실패한 배치는 완료 신호를 보내지 않는다 — dead-man's switch가 감지
    }

    @ParameterizedTest
    @EnumSource(Placement.class)
    void fire_interrupted_restoresInterruptFlagAndReports(Placement placement) throws InterruptedException {
        placingThrows(placement, new InterruptedException("interrupted"));

        bookAndFire(placement);

        assertThat(Thread.interrupted()).isTrue(); // 플래그 복원 확인 후 초기화
        assertThat(alerts()).containsExactly(placement.label + " 예약 실행 인터럽트 (거래일 " + TUE + ")");
        verifyNoInteractions(heartbeat);
    }

    @Test
    void fire_lockServiceThrows_isReportedToAdmin() throws InterruptedException {
        doThrow(new IllegalStateException("lock failed")).when(locks).tryRunJob(any(), any(), any());

        bookAndFire(Placement.CLOSE);

        assertThat(alerts()).containsExactly("마감 예약 실행 실패 (거래일 " + TUE + ")");
    }

    @ParameterizedTest
    @EnumSource(Placement.class)
    void fire_접수_도중_끊긴_날이면_이중_접수_확인을_알리고_실행한다(Placement placement) throws InterruptedException {
        phase(placement.job, TUE, PLACING);

        bookAndFire(placement);

        assertThat(alerts()).containsExactly("[재개 경고] " + placement.label + " 접수 도중 중단 — 이중 접수 확인 필요 (거래일 " + TUE + ")");
        verifyPlaced(placement);
    }

    // ── 수동 실행 ──

    @Test
    void runOpenNow_picksTradeDateWhoseWindowIsOpen() throws InterruptedException {
        phase(TradingBatchJob.OPEN, TUE, DONE); // 완료된 날도 다시 접수한다
        clock.now = kst(MON, 22, 35); // 저녁 개장 뒤 — 내일 거래일
        scheduler.runOpenNow();
        clock.now = kst(TUE, 1, 0);   // 자정 뒤 — 오늘 거래일
        scheduler.runOpenNow();

        verify(useCase, times(2)).placeOpen(List.of(), TUE);
        verify(locks, times(2)).tryRunJob(eq("trading-open"), eq(Duration.ofHours(2)), any());
        verifyNoInteractions(taskScheduler, errors, heartbeat);
    }

    // 개장 전 실행은 DONE을 남겨 그날 자동 개장을 건너뛰게 하고, 거절이 락을 쥐면 뒤이은 자동 개장이 막힌다
    @Test
    void runOpenNow_outsideWindowOrHoliday_alertsWithoutLock() throws InterruptedException {
        scheduler.runOpenNow();
        sessions.clear();
        scheduler.runOpenNow();

        assertThat(alerts()).hasSize(2).allMatch(a -> a.startsWith("[개장 접수 불가] 개장 창 밖 또는 휴장"));
        verifyNoInteractions(useCase, locks);
    }

    @Test
    void runCloseNow_insideWindow_placesImmediately() throws InterruptedException {
        clock.now = kst(TUE, 4, 40);

        scheduler.runCloseNow();

        verifyPlaced(Placement.CLOSE);
        assertThat(alerts()).isEmpty();
    }

    @Test
    void runCloseNow_rejections_alertWithoutLock() throws InterruptedException {
        clock.now = kst(TUE, 4, 55); // 접수 마감(04:50) 경과 — LOC가 다음 세션으로 넘어간다
        scheduler.runCloseNow();
        clock.now = kst(TUE, 4, 40);
        phase(TradingBatchJob.CLOSE, TUE, PLACED);
        scheduler.runCloseNow();
        sessions.clear();
        scheduler.runCloseNow();

        assertThat(alerts()).containsExactly(
                "[마감 접수 불가] 접수 창 밖 또는 거래일 경과 — " + TUE + ", 시각 " + kst(TUE, 4, 55),
                "[마감 접수 불가] 접수 완료 후 리포트 대기 중 — 거래일 " + TUE,
                "[마감 접수 불가] 휴장 — 거래일 " + TUE);
        verifyNoInteractions(useCase, locks);
    }

    @ParameterizedTest
    @EnumSource(Placement.class)
    void runNow_sessionLookupFails_alertsWithoutLock(Placement placement) throws InterruptedException {
        doThrow(new IllegalStateException("시장 세션 미적재")).when(calendar).findSession(any());

        runNow(placement);

        assertThat(alerts()).singleElement().asString().startsWith(placement.label + " 세션 조회 실패");
        verifyNoInteractions(useCase, locks);
    }

    // 자동 접수가 성공하면 락이 TTL까지 남는다 — 202만 받은 관리자가 실행되지 않은 것을 알 수 있어야 한다
    @ParameterizedTest
    @EnumSource(Placement.class)
    void runNow_락을_얻지_못하면_관리자에게_알린다(Placement placement) throws InterruptedException {
        doReturn(false).when(locks).tryRunJob(any(), any(), any());
        clock.now = placement.fireAt;

        runNow(placement);

        assertThat(alerts()).containsExactly("[" + placement.label + " 접수 불가] 이미 실행 중이거나 앞선 실행의 락이 남아 있음(주문 내역 확인) — 거래일 " + TUE);
        verifyNoInteractions(useCase);
    }

    @ParameterizedTest
    @EnumSource(Placement.class)
    void runNow_실패하면_락에_실패를_전달해_뒤이은_자동_접수를_막지_않는다(Placement placement) throws InterruptedException {
        when(contextFactory.buildAll(any())).thenThrow(new IllegalStateException("DB 오류"));
        clock.now = placement.fireAt;

        runNow(placement);

        assertThat(lockedJobResult).isFalse();
    }

    @Test
    void runCloseNow_접수_도중_끊긴_날이면_이중_접수_확인을_알리고_실행한다() throws InterruptedException {
        phase(TradingBatchJob.CLOSE, TUE, PLACING);
        clock.now = kst(TUE, 4, 40);

        scheduler.runCloseNow();

        assertThat(alerts()).containsExactly("[재개 경고] 마감 접수 도중 중단 — 이중 접수 확인 필요 (거래일 " + TUE + ")");
        verifyPlaced(Placement.CLOSE);
    }

    // ── 수동 실행 응답용 판정 ──

    private static ManualRunCheck check(@Nullable RejectReason reason, LocalDate tradeDate, Instant start, Instant end) {
        return new ManualRunCheck(reason, tradeDate, new TradingBatchStep.Window(start, end));
    }

    @Test
    void checkOpenNow_창이_열린_거래일을_받고_밖이면_가장_가까운_창을_알려준다() {
        Instant tueEnd = kst(TUE, 4, 30); // 마감 30분 전 = 04:30 경계
        clock.now = OPEN_AT.minusSeconds(1);
        assertThat(scheduler.checkOpenNow()).isEqualTo(check(RejectReason.OUTSIDE_WINDOW, TUE, OPEN_AT, tueEnd));
        clock.now = OPEN_AT; // 저녁 — 내일 거래일
        assertThat(scheduler.checkOpenNow()).isEqualTo(check(null, TUE, OPEN_AT, tueEnd));
        clock.now = tueEnd.minusSeconds(1); // 새벽 — 오늘 거래일
        assertThat(scheduler.checkOpenNow()).isEqualTo(check(null, TUE, OPEN_AT, tueEnd));
        clock.now = tueEnd;
        assertThat(scheduler.checkOpenNow()).isEqualTo(check(RejectReason.OUTSIDE_WINDOW, TUE, OPEN_AT, tueEnd));
        clock.now = kst(TUE, 20, 0); // 지난 오늘 창보다 다음 창이 가깝다
        assertThat(scheduler.checkOpenNow()).isEqualTo(check(RejectReason.OUTSIDE_WINDOW, WED, kst(TUE, 22, 30), kst(WED, 4, 30)));
        verifyNoInteractions(useCase, errors); // 판정만 한다 — 거절은 응답이 알린다
    }

    @Test
    void checkCloseNow_마감_90분_전부터_10분_전까지_받는다() {
        Instant start = kst(TUE, 3, 30);
        Instant end = kst(TUE, 4, 50);
        for (Instant inside : List.of(start, end.minusSeconds(1))) {
            clock.now = inside;
            assertThat(scheduler.checkCloseNow()).isEqualTo(check(null, TUE, start, end));
        }
        for (Instant outside : List.of(start.minusSeconds(1), end)) {
            clock.now = outside;
            assertThat(scheduler.checkCloseNow()).isEqualTo(check(RejectReason.OUTSIDE_WINDOW, TUE, start, end));
        }
        verifyNoInteractions(useCase, errors);
    }

    @Test
    void checkCloseNow_오늘이_휴장이면_내일_창을_알려준다() {
        clock.now = kst(MON, 4, 0);

        assertThat(scheduler.checkCloseNow()).isEqualTo(check(RejectReason.OUTSIDE_WINDOW, TUE, kst(TUE, 3, 30), kst(TUE, 4, 50)));
    }

    @ParameterizedTest
    @EnumSource(Placement.class)
    void check_락이_잡혀_있으면_ALREADY_RUNNING이다(Placement placement) {
        clock.now = placement.fireAt;
        when(locks.isLocked(placement.job.lockName())).thenReturn(true);

        assertThat(checkNow(placement).rejectReason()).isEqualTo(RejectReason.ALREADY_RUNNING);
    }

    // 자동 접수가 성공한 날은 락과 PLACED가 함께 남는다 — 락보다 구체적인 사유를 준다
    @Test
    void checkCloseNow_접수가_끝난_날은_락이_남아_있어도_REPORT_PENDING이다() {
        clock.now = ORDER_AT;
        phase(TradingBatchJob.CLOSE, TUE, PLACED);
        lenient().when(locks.isLocked(any())).thenReturn(true);

        assertThat(scheduler.checkCloseNow().rejectReason()).isEqualTo(RejectReason.REPORT_PENDING);
    }

    @ParameterizedTest
    @EnumSource(Placement.class)
    void check_오늘_내일_세션이_없으면_휴장이고_읽지_못하면_따로_알린다(Placement placement) {
        sessions.clear();
        assertThat(checkNow(placement)).isEqualTo(new ManualRunCheck(RejectReason.HOLIDAY, MON, null));

        doThrow(new IllegalStateException("시장 세션 미적재")).when(calendar).findSession(any());
        assertThat(checkNow(placement)).isEqualTo(new ManualRunCheck(RejectReason.CALENDAR_UNAVAILABLE, MON, null));
        verifyNoInteractions(errors);
    }

    // 실행은 오늘 세션만으로 받아 준다 — 연말처럼 내일 세션이 아직 없을 때 응답만 거절하면 안 된다
    @ParameterizedTest
    @EnumSource(Placement.class)
    void check_오늘_창_안이면_내일_세션을_읽지_못해도_받는다(Placement placement) {
        clock.now = kst(TUE, 4, 0);
        lenient().doThrow(new IllegalStateException("시장 세션 미적재")).when(calendar).findSession(WED);

        assertThat(checkNow(placement).rejectReason()).isNull();
    }

    private ManualRunCheck checkNow(Placement placement) {
        return placement == Placement.OPEN ? scheduler.checkOpenNow() : scheduler.checkCloseNow();
    }

    // ── 기동 재개 ──

    private void recoverAt(Instant at) {
        clock.now = at;
        scheduler.recover();
    }

    // 개장은 이미 끝난 날로 두고 마감만 본다
    private void recoverCloseAt(Instant at, TradingBatchPhase phase) {
        phase(TradingBatchJob.OPEN, TUE, DONE);
        phase(TradingBatchJob.CLOSE, TUE, phase);
        recoverAt(at);
    }

    @Test
    void recover_open_alertsAndResumesWithTakenOverLock() throws InterruptedException {
        recoverAt(kst(MON, 23, 0));

        assertThat(alerts()).containsExactly("[재개] trading-open 개장 배치 재실행 (phase=null, 거래일 " + TUE + ")");
        verify(locks).takeOverJob(eq("trading-open"), eq(Duration.ofHours(2)), any());
        verifyPlaced(Placement.OPEN);
        verify(heartbeat).pingOpen();
    }

    @Test
    void recover_closeNotPlaced_alertsAndResumesWithTakenOverLock() throws InterruptedException {
        recoverCloseAt(kst(TUE, 4, 40), STARTED);

        assertThat(alerts()).containsExactly("[재개] trading-close 마감 배치 재실행 (phase=STARTED, 거래일 " + TUE + ")");
        verify(locks).takeOverJob(eq("trading-close"), eq(Duration.ofHours(3)), any());
        verifyPlaced(Placement.CLOSE);
        verify(useCase, never()).reportClose(any(), any(), anyBoolean(), anyBoolean());
    }

    @ParameterizedTest
    @EnumSource(Placement.class)
    void recover_interruptedWhilePlacing_warnsThenResumes(Placement placement) throws InterruptedException {
        phase(TradingBatchJob.OPEN, TUE, DONE);
        phase(placement.job, TUE, PLACING);

        recoverAt(placement.fireAt.plusSeconds(60));

        String lock = placement.job.lockName();
        assertThat(alerts()).containsExactly(
                "[재개 경고] " + lock + " 접수 도중 중단 — 이중 접수 여부 확인 필요 (거래일 " + TUE + ") — SUBMITTING 잔류 주문은 재접수되지 않음",
                "[재개] " + lock + " " + placement.label + " 배치 재실행 (phase=PLACING, 거래일 " + TUE + ")");
        verifyPlaced(placement);
    }

    // 개장이 접수 도중 끊기고 창도 지났으면 재실행하지 못한다 — 결과를 모르는 주문이 남았을 수 있어 확인만 요청한다(설계 결정 3)
    @Test
    void recover_openInterruptedAndWindowPassed_warnsWithoutResuming() throws InterruptedException {
        phase(TradingBatchJob.OPEN, TUE, PLACING);
        phase(TradingBatchJob.CLOSE, TUE, DONE);

        recoverAt(kst(TUE, 10, 0));

        assertThat(alerts()).containsExactly("[재개 경고] trading-open 접수 도중 중단 — 이중 접수 여부 확인 필요 (거래일 " + TUE
                + ") — SUBMITTING 잔류 주문은 재접수되지 않음");
        verifyNoInteractions(useCase, locks);
    }

    @ParameterizedTest
    @NullSource
    @EnumSource(value = TradingBatchPhase.class, names = {"STARTED", "DONE"})
    void recover_openWindowPassedWithoutInterruption_isSilent(TradingBatchPhase phase) {
        phase(TradingBatchJob.OPEN, TUE, phase);
        phase(TradingBatchJob.CLOSE, TUE, DONE);

        recoverAt(kst(TUE, 10, 0));

        assertThat(bookedTimes()).containsExactlyInAnyOrder(kst(TUE, 22, 30), kst(WED, 4, 30), kst(WED, 5, 20)); // 내일분 예약만
        verifyNoInteractions(errors, useCase, locks);
    }

    @Test
    void recover_closeCutoffPassed_alertsAndReservesReport() {
        recoverCloseAt(kst(TUE, 4, 55), PLANNED);

        assertThat(alerts()).containsExactly("[재개 불가] trading-close 접수 마감 경과 (phase=PLANNED, 거래일 " + TUE + ") — 마감 매매 미접수, 수동 확인 필요");
        assertThat(bookedTimes()).contains(REPORT_AT); // 이미 접수된 주문의 체결은 원장에 반영한다
        verifyNoInteractions(useCase, locks);
    }

    @Test
    void recover_closeCutoffAndReportTimePassed_alertsAndReportsNow() throws InterruptedException {
        recoverCloseAt(kst(TUE, 5, 30), PLACING);

        assertThat(alerts()).extracting(a -> a.substring(0, a.indexOf(']') + 1))
                .containsExactly("[재개 경고]", "[재개 불가]", "[마감 접수 미완료]");
        verify(useCase).reportClose(List.of(), TUE, false, true);
        verify(useCase, never()).executeBatchNow(any(), any());
    }

    @Test
    void recover_placedBeforeReportTime_onlyReservesReport() {
        recoverCloseAt(kst(TUE, 4, 40), PLACED);

        assertThat(bookedTimes()).contains(REPORT_AT).doesNotContain(ORDER_AT);
        verifyNoInteractions(errors, useCase, locks);
    }

    @Test
    void recover_placedAfterReportTime_takesOverAndReportsWithoutCloseNotice() throws InterruptedException {
        recoverCloseAt(kst(TUE, 10, 0), PLACED);

        assertThat(alerts()).containsExactly("[재개] trading-close 접수 완료 이후 중단 — 리포트 재개 (거래일 " + TUE + ")");
        verify(locks).takeOver(eq("trading-close-report"), eq(Duration.ofHours(3)), any());
        verify(locks).release("trading-close-report"); // 리포트 락은 끝나면 바로 푼다
        verify(useCase).reportClose(List.of(), TUE, false, true);
        verify(useCase, never()).executeBatchNow(any(), any());
        verify(heartbeat).pingClose();
    }

    // 예약 등록만 실패한 날도 매시 재시도까지 미루지 않고 바로 리포트한다
    @Test
    void recover_reportReservationFails_stillReports() throws InterruptedException {
        phase(TradingBatchJob.OPEN, TUE, DONE);
        when(batchRunPort.findPhase(TradingBatchJob.CLOSE, TUE)).thenReturn(Optional.of(PLACED))
                .thenThrow(new IllegalStateException("DB 오류")).thenReturn(Optional.of(PLACED));

        recoverAt(kst(TUE, 10, 0));

        assertThat(alerts()).containsExactly("마감 리포트 예약 실패 (거래일 " + TUE + ")");
        verify(useCase).reportClose(List.of(), TUE, false, true);
    }

    // 예약하려고 다시 판정하는 사이 접수 창이 열렸으면 바로 접수한다 — 놓치면 다음 매시 보정은 창이 닫힌 뒤다
    @Test
    void recover_closeWindowOpensWhileReserving_resumesPlacement() throws InterruptedException {
        phase(TradingBatchJob.OPEN, TUE, DONE);
        clock.now = ORDER_AT.minusSeconds(61);
        when(batchRunPort.findPhase(TradingBatchJob.CLOSE, TUE)).thenAnswer(_ -> {
            Optional<TradingBatchPhase> phase = Optional.of(STARTED);
            clock.now = clock.now.plusMillis(600);
            return phase;
        });

        scheduler.recover();

        verifyPlaced(Placement.CLOSE);
    }

    // 오늘 복구가 길어져도 내일 예약이 늦지 않게 — 내일 마감 → 오늘 마감 → 오늘 개장 → 내일 개장
    @Test
    void recover_order_tomorrowCloseFirst() throws InterruptedException {
        recoverAt(kst(TUE, 0, 30));

        assertThat(bookedTimes()).containsExactly(kst(WED, 4, 30), kst(WED, 5, 20), ORDER_AT, REPORT_AT, kst(TUE, 22, 30));
        InOrder order = inOrder(taskScheduler, useCase);
        order.verify(taskScheduler).schedule(any(Runnable.class), eq(REPORT_AT));
        order.verify(useCase).placeOpen(List.of(), TUE);
        order.verify(taskScheduler).schedule(any(Runnable.class), eq(kst(TUE, 22, 30)));
    }

    @Test
    void recover_earlyCloseAfterOrderTime_resumesCloseAndSkipsOpen() throws InterruptedException {
        sessions.put(TUE, new MarketSessionTimes(OPEN_AT, kst(TUE, 2, 0)));

        recoverAt(kst(TUE, 1, 35));

        verifyPlaced(Placement.CLOSE);
        verify(useCase, never()).placeOpen(any(), any());
    }

    @Test
    void recover_oneStepFails_reportsAndContinuesOtherSteps() throws InterruptedException {
        doThrow(new IllegalStateException("boom")).when(locks).takeOverJob(eq("trading-close"), any(), any());

        recoverCloseAt(kst(TUE, 4, 40), null);

        assertThat(alerts()).endsWith("boom");
        assertThat(bookedTimes()).contains(kst(WED, 4, 30), kst(TUE, 22, 30));
    }

    @Test
    void recover_sessionLookupFails_reportsAndContinuesOtherDays() throws InterruptedException {
        doThrow(new IllegalStateException("not loaded")).when(calendar).findSession(WED);

        recoverAt(kst(TUE, 0, 30));

        assertThat(alerts()).contains("not loaded", "개장 예약 실패 (거래일 " + WED + ")");
        assertThat(bookedTimes()).contains(ORDER_AT, REPORT_AT);
        verifyPlaced(Placement.OPEN);
    }

    @Test
    void recover_interrupted_stopsRemainingSteps() throws InterruptedException {
        doThrow(new InterruptedException("shutdown")).when(useCase).executeBatchNow(any(), any());

        recoverCloseAt(kst(TUE, 4, 40), null);

        assertThat(Thread.interrupted()).isTrue(); // 플래그 복원 확인 후 초기화 — 다음 기동이 이어받는다
        assertThat(bookedTimes()).doesNotContain(kst(TUE, 22, 30));
    }

    @ParameterizedTest
    @EnumSource(Placement.class)
    void recover_실패하면_락에_실패를_전달한다(Placement placement) {
        when(contextFactory.buildAll(any())).thenThrow(new IllegalStateException("DB 오류"));
        if (placement == Placement.CLOSE) phase(TradingBatchJob.OPEN, TUE, DONE);

        recoverAt(placement.fireAt.plusSeconds(60));

        assertThat(lockedJobResult).isFalse();
    }

    @Test
    void onReady_localProfile_doesNotRecover() {
        environment.setActiveProfiles("local");
        scheduler.onReady();
        verify(calendar, timeout(200).times(0)).findSession(any());

        environment.setActiveProfiles("prod");
        scheduler.onReady();
        verify(calendar, timeout(2000).atLeastOnce()).findSession(WED.minusDays(1));
    }

    // ── 마감 리포트 ──

    @Test
    void fireReport_placed_reportsWithCloseNoticeAndPings() throws InterruptedException {
        phase(TradingBatchJob.CLOSE, TUE, PLACED);

        bookAndFire(REPORT_AT, REPORT_AT);

        // 접수 락(trading-close)은 성공 후 TTL까지 유지되므로 리포트는 별도 락을 잡고 끝나면 푼다
        verify(locks).tryRun(eq("trading-close-report"), eq(Duration.ofHours(3)), any());
        verify(locks).release("trading-close-report");
        verify(useCase).reportClose(List.of(), TUE, true, false);
        verify(heartbeat).pingClose();
    }

    @Test
    void fireReport_firedEarly_rebooksSameTimeWithoutReporting() {
        phase(TradingBatchJob.CLOSE, TUE, PLACED);

        bookAndFire(REPORT_AT, REPORT_AT.minusSeconds(5)); // 1초 하한보다 이르게

        assertThat(bookedTimes()).filteredOn(REPORT_AT::equals).hasSize(2);
        verifyNoInteractions(useCase);
    }

    @Test
    void fireReport_lockNotAcquired_skipsWithoutAlert() throws InterruptedException {
        doReturn(false).when(locks).tryRun(any(), any(), any());

        bookAndFire(REPORT_AT, REPORT_AT);

        verifyNoInteractions(useCase, errors);
    }

    @Test
    void fireReport_deferredTickers_retriesTenMinutesLaterWithAlert() throws InterruptedException {
        phase(TradingBatchJob.CLOSE, TUE, PLACED);
        when(useCase.reportClose(List.of(), TUE, true, false)).thenReturn(Set.of(StrategyTicker.TQQQ));
        bookAndFire(REPORT_AT, REPORT_AT);
        clock.now = REPORT_AT.plus(Duration.ofMinutes(10));

        booked(clock.now).task().run();

        verify(useCase).reportClose(List.of(), TUE, false, true); // 재시도는 장 마감 알림 없이, 그때도 없으면 보류를 알린다
    }

    // 접수된 주문은 리포트하되 핑은 보내지 않아 접수 누락이 가려지지 않게 한다
    @Test
    void 접수가_끝나지_않은_날의_리포트는_관리자에게_알리고_핑을_보내지_않는다() throws InterruptedException {
        phase(TradingBatchJob.CLOSE, TUE, PLACING);

        bookAndFire(REPORT_AT, REPORT_AT);

        verify(useCase).reportClose(List.of(), TUE, true, false);
        assertThat(alerts()).singleElement().asString().startsWith("[마감 접수 미완료]");
        // 조기 마감일은 리포트가 하트비트 슬롯(04:35)보다 먼저 DONE을 남긴다 — 그래도 핑하지 않는다
        phase(TradingBatchJob.CLOSE, TUE, DONE);
        scheduler.pingCloseHeartbeatSlot();
        verifyNoInteractions(heartbeat);
    }

    private void reconcileAt(Instant at, TradingBatchPhase phase) {
        clock.now = at;
        phase(TradingBatchJob.CLOSE, TUE, phase);
        scheduler.reconcile();
    }

    // 접수가 끝나지 않은 날(중단·미실행)도 재시도 대상이다 — 매시 재시도가 이미 접수된 주문의 리포트를 이어받는다
    @ParameterizedTest
    @NullSource
    @EnumSource(value = TradingBatchPhase.class, names = {"PLACED", "PLACING"})
    void reconcile_unfinishedReportAfterRetryWindow_retries(TradingBatchPhase phase) throws InterruptedException {
        reconcileAt(RETRY_FROM, phase);

        booked(RETRY_FROM).task().run();

        verify(locks).tryRun(eq("trading-close-report"), eq(Duration.ofHours(3)), any());
        verify(locks, never()).takeOver(any(), any(), any());
        verify(useCase).reportClose(List.of(), TUE, false, true);
        verify(useCase, never()).executeBatchNow(any(), any());
    }

    // 지난 거래일 미리포트는 배치 단계와 무관하게 오래된 날부터 그 전략만 다시 리포트한다
    @Test
    void reconcile_unreportedPastDays_reportsOldestFirstForThoseStrategiesOnly() throws InterruptedException {
        Strategy missing = aStrategy().build();
        Strategy healthy = aStrategy().build();
        when(batchRunPort.findUnreportedBefore(WED)).thenReturn(List.of(new UnreportedDay(missing.id(), MON), new UnreportedDay(missing.id(), TUE)));
        when(strategyPort.findAllActive(ACTIVE_USER_IDS)).thenReturn(List.of(missing, healthy));

        reconcileAt(kst(WED, 0, 5), DONE);
        booked(kst(WED, 0, 5)).task().run();

        InOrder order = inOrder(useCase);
        order.verify(useCase).reportClose(List.of(), MON, false, true);
        order.verify(useCase).reportClose(List.of(), TUE, false, true);
        verify(contextFactory, times(2)).buildAll(List.of(missing));
    }

    @Test
    void reconcile_retryPending_doesNotScheduleTwice() {
        reconcileAt(RETRY_FROM, PLACED);
        scheduler.reconcile(); // 앞 예약(future.isDone()=false)이 아직 대기 중

        assertThat(bookedTimes()).filteredOn(RETRY_FROM::equals).hasSize(1);
    }

    @Test
    void reconcile_beforeRetryWindowOrDoneOrHoliday_doesNotRetry() {
        reconcileAt(RETRY_FROM.minusSeconds(1), PLACED);
        assertThat(bookedTimes()).doesNotContain(clock.now);
        reconcileAt(RETRY_FROM, DONE); // 끝난 리포트는 기다릴 것이 없다
        assertThat(bookedTimes()).doesNotContain(clock.now);

        sessions.clear(); // 휴장일은 배치 행이 없어도 기다릴 리포트가 없다
        bookings.clear();
        reconcileAt(RETRY_FROM, null);
        assertThat(bookings).isEmpty();
    }

    @Test
    void reconcile_retryLockHeld_skipsSilentlyWithoutTakeOver() throws InterruptedException {
        doReturn(false).when(locks).tryRun(any(), any(), any());
        reconcileAt(RETRY_FROM, PLACED);

        booked(RETRY_FROM).task().run();

        verify(locks, never()).takeOver(any(), any(), any());
        verifyNoInteractions(useCase, errors);
    }

    @Test
    void reconcile_afterMidnightWithReportDone_doesNotAlert() {
        reconcileAt(kst(WED, 0, 5), DONE);

        verifyNoInteractions(errors);
    }

    // 리포트가 끝나지 않은 채 자정을 넘기면 자동 재시도가 있다는 사실과 함께 1회만 알린다
    @Test
    void reconcile_afterMidnightWithUnfinishedReport_alertsOnce() {
        reconcileAt(kst(WED, 0, 5), PLACED);
        scheduler.reconcile();

        assertThat(alerts()).singleElement().asString().startsWith("[마감 리포트 미반영]").contains("자동으로 다시 리포트");
    }

    // ── 하트비트 슬롯 — healthchecks.io 체크(개장 22:30 월~금, 마감 04:30 화~토) 뒤에 발화해야 그날 몫으로 센다 ──

    @Test
    void heartbeatSlotCrons_fireAfterHealthchecksSlots() {
        ZonedDateTime thursdayEvening = ZonedDateTime.of(2026, 11, 26, 21, 0, 0, 0, TimeZones.KST);
        Map<String, String> slotByCron = Map.of(TradingBatchScheduler.OPEN_HEARTBEAT_CRON, "0 30 22 * * MON-FRI",
                TradingBatchScheduler.CLOSE_HEARTBEAT_CRON, "0 30 4 * * TUE-SAT");

        assertThat(slotByCron).allSatisfy((cron, slotCron) -> {
            ZonedDateTime slot = CronExpression.parse(slotCron).next(thursdayEvening);
            assertThat(CronExpression.parse(cron).next(thursdayEvening)).isAfter(slot).isBefore(slot.plusHours(2)); // grace 2h 안
        });
    }

    // 개장 슬롯은 내일 거래일, 마감 슬롯은 오늘 거래일을 본다 — 둘 다 화요일 몫이 되는 시각에 부른다
    private void pingSlots() {
        clock.now = kst(MON, 22, 35);
        scheduler.pingOpenHeartbeatSlot();
        clock.now = kst(TUE, 4, 35);
        scheduler.pingCloseHeartbeatSlot();
    }

    @Test
    void heartbeatSlot_holidayWithoutSession_pings() {
        sessions.clear();

        pingSlots();

        verify(heartbeat).pingOpen();
        verify(heartbeat).pingClose();
    }

    @Test
    void heartbeatSlot_batchAlreadyDone_pings() {
        phase(TradingBatchJob.OPEN, TUE, DONE);
        phase(TradingBatchJob.CLOSE, TUE, DONE);

        pingSlots();

        verify(heartbeat).pingOpen();
        verify(heartbeat).pingClose();
    }

    // 완료 핑이 대신 간다 — 실패한 배치를 슬롯 핑이 덮으면 안 된다
    @Test
    void heartbeatSlot_batchStillPending_doesNotPing() {
        phase(TradingBatchJob.OPEN, TUE, STARTED);
        phase(TradingBatchJob.CLOSE, TUE, PLACED);

        pingSlots();

        verifyNoInteractions(heartbeat);
    }

    @Test
    void heartbeatSlot_calendarNotLoaded_doesNotPingOrThrow() {
        doThrow(new IllegalStateException("시장 세션 미적재")).when(calendar).findSession(any());

        pingSlots();

        verifyNoInteractions(heartbeat);
    }

    private static BatchContext context(Strategy strategy) {
        return new BatchContext(strategy, aStrategyCycle().strategyId(strategy.id()).build(),
                TradingFixtures.tradingAccount(strategy.accountId(), USER_ID), TradingFixtures.tradingUserProfile(USER_ID));
    }
}
