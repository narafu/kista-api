package com.kista.tradingcore.trading.adapter.in.schedule;

import com.kista.shared.kernel.StrategyTicker;
import com.kista.shared.platform.role.ConditionalOnWorkerRole;
import com.kista.shared.platform.scheduling.SchedulerJobRunner;
import com.kista.shared.platform.scheduling.SchedulerLockService;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.domain.model.MarketSessionTimes;
import com.kista.tradingcore.trading.application.port.output.HeartbeatPort;
import com.kista.tradingcore.trading.application.port.output.StrategyPort;
import com.kista.tradingcore.trading.application.port.output.TradingBatchRunPort;
import com.kista.tradingcore.trading.application.port.output.TradingErrorReportPort;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.trading.application.service.TradingExecutionFacade;
import com.kista.tradingcore.trading.domain.model.BatchContext;
import com.kista.tradingcore.trading.domain.model.ManualRunCheck;
import com.kista.tradingcore.trading.domain.model.ManualRunCheck.RejectReason;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.TradingBatchJob;
import com.kista.tradingcore.trading.domain.model.TradingBatchPhase;
import com.kista.tradingcore.trading.domain.model.TradingBatchStep;
import com.kista.tradingcore.trading.domain.model.TradingBatchStep.Decision;
import com.kista.tradingcore.trading.domain.model.TradingBatchStep.Kind;
import com.kista.tradingcore.trading.domain.model.TradingBatchStep.Trigger;
import com.kista.tradingcore.trading.domain.model.UnreportedDay;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.env.Environment;
import org.springframework.modulith.NamedInterface;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.stream.Collectors;
import java.util.stream.Stream;

// 매매 배치 세 단계(개장 접수·마감 접수·마감 리포트)의 예약·실행·재개를 맡는다. 언제 무엇을 할지는 판정표(TradingBatchStep)가 정한다
// cron이 아니라 거래일마다 실제 세션 시각(us_market_sessions)에 TaskScheduler로 1회 예약한다 — 예약은 메모리라 기동 재개와 매시 05분 보정이 오늘·내일분을 다시 건다
// 재개는 단일 인스턴스·비겹침 배포 전제(잔여 락 인수)
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnWorkerRole // web role(kista-api)에서는 미등록 — 운영 DB·텔레그램 중복 실행 방지
@NamedInterface("api")
public class TradingBatchScheduler {

    private final TradingExecutionFacade useCase;
    private final StrategyPort strategyPort;        // ACTIVE 전략 목록 조회
    private final TradingUserProfilePort userProfilePort; // 활성 사용자 id — 전략 조회 필터
    private final SchedulerLockService schedulerLockService;
    private final BatchContextFactory contextFactory;
    private final SchedulerJobRunner jobRunner;
    private final HeartbeatPort heartbeatPort; // dead-man's switch 핑
    private final TradingErrorReportPort errorReportPort; // 재개·누락·수동 실행 거부 관리자 알림
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입
    private final MarketCalendarPort marketCalendarPort;
    private final TradingBatchRunPort batchRunPort;
    private final TaskScheduler taskScheduler;
    private final TradingBatchSerialExecutor serialExecutor;
    private final Environment environment; // local 프로파일에서 기동 재개를 끈다
    private final Map<TradingBatchStep, Reservation> reservations = new HashMap<>(); // (단계, 거래일)별 메모리 예약
    // ponytail: 접수가 끝나지 않은 날 — 리포트가 DONE을 남겨도 하트비트 슬롯이 핑하지 않게 한다. 메모리라 조기 마감일 리포트~04:35 사이 재기동이면 잊는다(관리자 알림은 이미 갔다)
    private final Set<LocalDate> placementMissedDays = ConcurrentHashMap.newKeySet();
    private final Set<LocalDate> cutoffAlerted = ConcurrentHashMap.newKeySet(); // 리포트 미반영 거래일 알림을 프로세스당 1회로
    private ScheduledFuture<?> reportRetry; // 보류된 마감 리포트 재시도 1회분 — 끝나기 전 매시 보정이 겹쳐 예약하지 않게

    private static final Duration OPEN_LOCK_TTL = Duration.ofHours(2);  // 개장 배치 락 보유시간
    private static final Duration CLOSE_LOCK_TTL = Duration.ofHours(3); // 마감 배치·리포트 락 보유시간
    static final String REPORT_LOCK = TradingBatchJob.CLOSE.lockName() + "-report"; // 리포트 전용 락 — 접수 락은 성공 후 TTL까지 유지돼 같은 이름이면 리포트가 3시간 막힌다
    static final Duration REPORT_RETRY_AFTER = Duration.ofMinutes(40); // 리포트(마감 +20분)와 확정 종가 재조회(+10분)가 끝난 뒤에만 보류 리포트를 재시도
    static final Duration CLOSE_RETRY_DELAY = Duration.ofMinutes(10);  // 예약 리포트에서 확정 종가가 빠진 종목을 다시 리포트하기까지 대기
    static final String OPEN_HEARTBEAT_CRON = "0 35 22 * * MON-FRI"; // healthchecks.io 개장 체크 슬롯(22:30) 5분 뒤 — 시계 오차에도 슬롯 전으로 세지 않게
    static final String CLOSE_HEARTBEAT_CRON = "0 35 4 * * TUE-SAT"; // healthchecks.io 마감 체크 슬롯(04:30) 5분 뒤 — 이유는 위와 같다

    // 리포트 실행 경로 — 예약된 첫 실행만 장 마감 알림을 보내고, 보류 종목은 알리는 대신 재조회를 예약한다
    private enum ReportRun { SCHEDULED, RETRY }

    private record Reservation(Instant fireAt, ScheduledFuture<?> future) {}

    // ── 기동 재개 ──

    // 기동을 막지 않도록 별도 VT에서 실행 — 재개 배치는 길게 돈다
    @EventListener(ApplicationReadyEvent.class)
    @Order(Ordered.LOWEST_PRECEDENCE) // 캘린더 기동 적재(MarketCalendarRefreshScheduler.onStartup) 뒤 — 첫 배포 시 빈 세션 테이블로 예약이 빠지지 않게
    void onReady() {
        // local은 상시 기동이 아니라 기동마다 "재개 불가"를 운영과 같은 관리자 봇에 보낸다 — 재개만 끄고 매시 보정·예약은 둔다
        if (environment.matchesProfiles("local")) return;
        Thread.ofVirtual().name("trading-batch-recover").start(this::recover);
    }

    // 오늘·내일 거래일의 끝나지 않은 단계를 잇는다. 내일 마감 예약을 먼저 걸어 오늘 복구가 길어져도 예약이 늦지 않게 하고,
    // 단계마다 실패를 격리한다 — 한 거래일 복구 실패가 다른 거래일 예약·개장 재개를 막지 않게
    void recover() {
        LocalDate today = LocalDate.now(clock.withZone(TimeZones.KST));
        if (!isolated(() -> recoverClose(today.plusDays(1)))) return;
        if (!isolated(() -> recoverClose(today))) return;
        if (!isolated(() -> recoverOpen(today))) return;
        isolated(() -> recoverOpen(today.plusDays(1)));
    }

    // 인터럽트면 false(이후 단계 중단), 그 밖의 실패는 관리자 알림 후 다음 단계 계속
    private boolean isolated(SchedulerLockService.LockedTask task) {
        try {
            task.run();
            return true;
        } catch (InterruptedException _) {
            Thread.currentThread().interrupt(); // 재개 도중 다시 종료 — 다음 기동이 이어받음
            return false;
        } catch (Exception e) {
            log.error("매매 배치 재개 실패: {}", e.getMessage(), e);
            notifyAdmin(e);
            return true;
        }
    }

    private void recoverClose(LocalDate tradeDate) throws InterruptedException {
        TradingBatchStep place = new TradingBatchStep(Kind.CLOSE_PLACE, tradeDate);
        switch (decide(place, Trigger.AUTOMATIC)) {
            case Decision.Reserve _ -> {
                // 예약하며 다시 판정하는 사이 접수 창이 열렸으면 바로 잇는다 — 다음 매시 보정은 접수 창이 닫힌 뒤다
                if (reserveClose(tradeDate) instanceof Decision.Run run) resumePlacement(place, run);
            }
            case Decision.Run run -> resumePlacement(place, run); // 리포트 예약은 접수가 끝나면 건다
            // 접수는 못 해도 개장 접수분·중단 전 접수분의 체결은 리포트한다
            case Decision.Missed missed -> {
                if (missed.warnInterrupted()) warnInterruptedOnRecover(place);
                alert(missed.alert());
                recoverReport(tradeDate);
            }
            case Decision.Skip _ -> recoverReport(tradeDate); // 접수 완료(PLACED)면 리포트만 남았다 — 휴장·DONE은 리포트 판정도 Skip
        }
    }

    // 리포트 시각 전이면 끊긴 것이 없다 — 알림 없이 예약만 한다. 지났으면 이전 프로세스 락을 인수해 리포트 미완료 전략만 리포트
    private void recoverReport(LocalDate tradeDate) throws InterruptedException {
        Decision decision = reserve(new TradingBatchStep(Kind.CLOSE_REPORT, tradeDate), true);
        // null(예약 실패, 이미 알림)이면 매시 재시도까지 미루지 않고 한 번 더 시도한다 — 리포트가 스스로 다시 판정한다
        if (decision != null && !(decision instanceof Decision.Run)) return;
        // 접수가 끝나지 않은 날은 리포트가 "[마감 접수 미완료]"로 따로 알린다
        if (decision instanceof Decision.Run run && !run.warnInterrupted()) alert("[재개] trading-close 접수 완료 이후 중단 — 리포트 재개 (거래일 " + tradeDate + ")");
        serialExecutor.run(() -> runReportLocked(true, tradeDate, ReportRun.RETRY));
    }

    // 개장 전이면 예약, 창 안이면 재실행, 휴장·완료면 조용히 넘긴다. 창이 지났으면 접수 도중 끊긴 날만 이중 접수 확인을 알린다
    private void recoverOpen(LocalDate tradeDate) throws InterruptedException {
        TradingBatchStep open = new TradingBatchStep(Kind.OPEN_PLACE, tradeDate);
        Decision decision = reserve(open, true);
        if (decision instanceof Decision.Run run) resumePlacement(open, run);
        if (decision instanceof Decision.Missed missed && missed.warnInterrupted()) warnInterruptedOnRecover(open);
    }

    // 이전 프로세스 락을 인수해 접수 배치 전체 재실행 (slot 멱등 재계획)
    private void resumePlacement(TradingBatchStep step, Decision.Run run) throws InterruptedException {
        if (run.warnInterrupted()) warnInterruptedOnRecover(step);
        alert("[재개] " + step.kind().job().lockName() + " " + label(step) + " 배치 재실행 (phase=" + findPhase(step).orElse(null)
                + ", 거래일 " + step.tradeDate() + ")");
        // 중단 경고는 위에서 이미 보냈다
        serialExecutor.run(() -> schedulerLockService.takeOverJob(step.kind().job().lockName(), lockTtl(step),
                () -> place(step, Trigger.AUTOMATIC)));
    }

    private void warnInterruptedOnRecover(TradingBatchStep step) {
        alert("[재개 경고] " + step.kind().job().lockName() + " 접수 도중 중단 — 이중 접수 여부 확인 필요 (거래일 " + step.tradeDate()
                + ") — SUBMITTING 잔류 주문은 재접수되지 않음");
    }

    // ── 예약 ──

    // 예약 누락·세션 시각 변경 보정 — 매시 오늘·내일 예약을 다시 맞춘다. 접수는 예약만 하고 실행하지 않는다:
    // 실행하면 실패한 접수를 매시 자동 재실행하고, 돌고 있는 배치(PLACING)를 중단으로 오인한다. 리포트만 재시도를 예약한다
    // 같은 세션 조회 실패는 마감 접수 예약이 한 번만 알린다
    @Scheduled(cron = "0 5 * * * *", zone = TimeZones.KST_ID)
    public void reconcile() {
        LocalDate today = LocalDate.now(clock.withZone(TimeZones.KST));
        for (LocalDate tradeDate : List.of(today, today.plusDays(1))) {
            reserve(new TradingBatchStep(Kind.OPEN_PLACE, tradeDate), false);
            reserveClose(tradeDate);
        }
        alertUnreportedPastDay(today.minusDays(1)); // 재시도가 그날을 DONE으로 바꾸기 전에 확인한다
        retryDeferredReport(today);
    }

    // 마감 접수·리포트 예약 — 리포트 쪽 실패는 같은 세션 조회 실패를 접수 예약이 이미 알리므로 로그만
    private Decision reserveClose(LocalDate tradeDate) {
        Decision decision = reserve(new TradingBatchStep(Kind.CLOSE_PLACE, tradeDate), true);
        reserve(new TradingBatchStep(Kind.CLOSE_REPORT, tradeDate), false);
        return decision;
    }

    // 판정이 Reserve면 예약한다 — 같은 단계를 여러 번 불러도 콜백은 하나만 등록한다
    // 반환: 판정표 결과(기동 재개가 Run이면 바로 실행한다). 실패는 alertOnFail이면 관리자 알림, 아니면 로그만 남기고 null
    private synchronized Decision reserve(TradingBatchStep step, boolean alertOnFail) {
        try {
            Decision decision = decide(step, Trigger.AUTOMATIC);
            Instant fireAt = decision instanceof Decision.Reserve reserve ? reserve.fireAt() : null;
            Reservation existing = reservations.get(step);
            if (existing != null) {
                // 같은 시각이거나 이미 발화(실행 중 포함)한 예약은 건드리지 않는다 — 실행 중 취소·재등록하면 이중 실행된다
                // 창이 이미 열렸으면(Run) 남은 예약에 맡긴다 — 이 메서드는 실행하지 않으므로 취소하면 접수가 빠진다(시각이 앞당겨진 날은 옛 시각에 늦게라도 접수한다)
                if (existing.fireAt().equals(fireAt) || existing.future().isDone()
                        || !clock.instant().isBefore(existing.fireAt()) || decision instanceof Decision.Run) return decision;
                // 캘린더 갱신으로 시각이 바뀌었거나 휴장·완료가 됐으면 기존 예약을 취소하고 다시 등록한다
                existing.future().cancel(false);
                reservations.remove(step);
                log.warn("{} 예약 변경 — 거래일 {}: {} → {}", label(step), step.tradeDate(), existing.fireAt(), fireAt);
            }
            if (fireAt == null) return decision;
            book(step, fireAt);
            reservations.entrySet().removeIf(entry -> entry.getKey().tradeDate().isBefore(step.tradeDate()) && entry.getValue().future().isDone());
            return decision;
        } catch (Exception e) {
            if (alertOnFail) report(label(step) + " 예약 실패 (거래일 " + step.tradeDate() + ")", e);
            else log.warn("{} 예약 실패 (거래일 {}): {}", label(step), step.tradeDate(), e.getMessage());
            return null;
        }
    }

    private synchronized void book(TradingBatchStep step, Instant fireAt) {
        ScheduledFuture<?> future = taskScheduler.schedule(() -> fire(step), fireAt);
        if (future == null) throw new IllegalStateException(label(step) + " 예약이 등록되지 않았습니다: " + step.tradeDate());
        reservations.put(step, new Reservation(fireAt, future));
    }

    // 예약이 벽시계보다 조금 일찍 발화했으면 그 시각에 다시 예약한다 — 최소 1초 뒤(예약기 시계와 판정 시계가 어긋나도 즉시 재발화가 반복되지 않게)
    private void rebook(TradingBatchStep step, Decision.Reserve reserve) {
        Instant minAt = clock.instant().plusSeconds(1);
        book(step, reserve.fireAt().isBefore(minAt) ? minAt : reserve.fireAt());
    }

    private synchronized boolean isBooked(TradingBatchStep step) {
        return reservations.containsKey(step);
    }

    // ── 예약 발화 ──

    private void fire(TradingBatchStep step) {
        switch (step.kind()) {
            case OPEN_PLACE -> {
                ensureCloseReserved(step.tradeDate()); // 개장이 밀리거나 실패해도 그 거래일 마감은 돌게 먼저 맞춘다
                serially("개장 예약 실행", step.tradeDate(), () -> firePlacement(step));
            }
            case CLOSE_PLACE -> serially("마감 예약 실행", step.tradeDate(), () -> firePlacement(step));
            // 락을 못 잡으면(다른 실행 중) 매시 보정의 재시도가 이어받는다
            case CLOSE_REPORT -> serially("마감 리포트 실행", step.tradeDate(), () -> {
                if (!runReportLocked(false, step.tradeDate(), ReportRun.SCHEDULED)) {
                    log.warn("마감 리포트 락 획득 실패 — 매시 보정 재시도에 맡김 (거래일 {})", step.tradeDate());
                }
            });
        }
    }

    // 개장 발화 때 마감 예약이 없는데 예약 시각도 지났으면 그날 마감이 돌지 않는다 — 관리자에게 알린다
    private void ensureCloseReserved(LocalDate tradeDate) {
        Decision decision = reserveClose(tradeDate);
        boolean passed = decision instanceof Decision.Run || decision instanceof Decision.Missed;
        if (passed && !isBooked(new TradingBatchStep(Kind.CLOSE_PLACE, tradeDate))) {
            alert("[마감 예약 누락] 예약 시각 경과 — 거래일 " + tradeDate);
        }
    }

    private void firePlacement(TradingBatchStep step) throws InterruptedException {
        switch (decideOrReport(step, Trigger.AUTOMATIC)) {
            case null -> {} // 세션 조회 실패 — 이미 알렸다
            case Decision.Run run -> {
                boolean acquired = schedulerLockService.tryRunJob(step.kind().job().lockName(), lockTtl(step),
                        () -> warnAndPlace(step, Trigger.AUTOMATIC, run));
                // 락을 못 잡았는데 접수가 끝나지도 않았으면 알린다 — 다른 실행이 락을 쥔 채 끝내지 못하면 자동 접수가 조용히 빠진다(실패한 실행의 락은 바로 풀린다)
                if (!acquired && !(decide(step, Trigger.AUTOMATIC) instanceof Decision.Skip)) {
                    alert("[" + label(step) + " 예약 누락] 락 획득 실패 — 거래일 " + step.tradeDate());
                }
            }
            case Decision.Missed missed -> alert(missedAlert(step, Trigger.AUTOMATIC, missed));
            case Decision.Reserve reserve -> rebook(step, reserve);
            case Decision.Skip skip -> log.info("{} 배치 건너뜀 — 거래일 {}: {}", label(step), step.tradeDate(), skip.reason());
        }
    }

    // 직렬화해 실행하고 실패를 관리자에게 알린다 — 스케줄러 스레드로 예외가 새지 않게
    private void serially(String what, LocalDate tradeDate, SchedulerLockService.LockedTask task) {
        try {
            serialExecutor.run(task);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            report(what + " 인터럽트 (거래일 " + tradeDate + ")", e);
        } catch (Exception e) {
            report(what + " 실패 (거래일 " + tradeDate + ")", e);
        }
    }

    // ── 수동 실행 — 판정은 락을 잡기 전에 한다(창 밖 거절이 락을 건드리지 않는다) ──

    // 수동 실행 응답용 사전 판정 — 거절하면 부르는 쪽이 실행 스레드를 띄우지 않으므로 관리자 알림 없이 사유만 돌려준다
    public ManualRunCheck checkOpenNow() {
        return checkManual(Kind.OPEN_PLACE);
    }

    public ManualRunCheck checkCloseNow() {
        return checkManual(Kind.CLOSE_PLACE);
    }

    private ManualRunCheck checkManual(Kind kind) {
        Instant now = clock.instant();
        LocalDate today = LocalDate.now(clock.withZone(TimeZones.KST));
        TradingBatchStep nearest = null;
        MarketSessionTimes nearestSession = null;
        try {
            // 오늘 창이 열려 있으면 내일 세션은 읽지 않는다 — 실행 스레드가 받아 줄 요청을 내일 조회 실패로 거절하지 않게
            for (LocalDate date : List.of(today, today.plusDays(1))) {
                MarketSessionTimes session = marketCalendarPort.findSession(date).orElse(null);
                if (session == null) continue;
                TradingBatchStep step = new TradingBatchStep(kind, date);
                if (nearest == null || step.manualWindow(session).distanceFrom(now).compareTo(nearest.manualWindow(nearestSession).distanceFrom(now)) < 0) {
                    nearest = step;
                    nearestSession = session;
                }
                if (nearest.manualWindow(nearestSession).contains(now)) break;
            }
        } catch (RuntimeException e) {
            log.warn("수동 실행 판정 — 세션 조회 실패 (기준일 {}): {}", today, e.getMessage());
            return new ManualRunCheck(RejectReason.CALENDAR_UNAVAILABLE, today, null);
        }
        if (nearest == null) return new ManualRunCheck(RejectReason.HOLIDAY, today, null);
        return new ManualRunCheck(rejectReason(nearest, nearestSession, now), nearest.tradeDate(), nearest.manualWindow(nearestSession));
    }

    // 접수할 수 있으면 null. 자동 접수가 성공하면 PLACED와 락이 함께 남으므로 더 구체적인 리포트 대기를 먼저 본다
    private @Nullable RejectReason rejectReason(TradingBatchStep step, MarketSessionTimes session, Instant now) {
        if (!step.manualWindow(session).contains(now)) return RejectReason.OUTSIDE_WINDOW;
        // 창 안에서 표가 거절하는 경우는 접수가 끝난 마감뿐이다(M3)
        if (!(step.decide(Optional.of(session), findPhase(step), now, Trigger.MANUAL) instanceof Decision.Run)) return RejectReason.REPORT_PENDING;
        return schedulerLockService.isLocked(step.kind().job().lockName()) ? RejectReason.ALREADY_RUNNING : null;
    }

    // 지금 개장 창(개장 ~ 마감 30분 전) 안인 거래일만 즉시 실행한다. 창은 오늘·내일 거래일 중 하나에만 열린다(저녁 개장 뒤 = 내일, 자정 뒤 = 오늘)
    public void runOpenNow() throws InterruptedException {
        serialExecutor.run(() -> {
            Optional<LocalDate> tradeDate = manualOpenTradeDate();
            if (tradeDate.isEmpty()) return;
            placeManually(new TradingBatchStep(Kind.OPEN_PLACE, tradeDate.get()), new Decision.Run(false));
        });
    }

    // 오늘 마감 접수 창 안이면 즉시 접수한다 — 리포트는 마감 +20분 예약이 한다
    public void runCloseNow() throws InterruptedException {
        TradingBatchStep step = new TradingBatchStep(Kind.CLOSE_PLACE, LocalDate.now(clock.withZone(TimeZones.KST)));
        serialExecutor.run(() -> {
            switch (decideOrReport(step, Trigger.MANUAL)) {
                case null -> {} // 세션 조회 실패 — 이미 알렸다
                case Decision.Run run -> placeManually(step, run);
                case Decision.Missed missed -> alert(missed.alert());
                case Decision.Skip skip -> alert("[마감 접수 불가] " + skip.reason() + " — 거래일 " + step.tradeDate());
                case Decision.Reserve _ -> throw new IllegalStateException("수동 마감 판정에는 예약이 없습니다: " + step);
            }
        });
    }

    // 지금 개장 창이 열린 거래일 — 없거나 세션을 읽지 못하면 관리자에게 알리고 empty
    private Optional<LocalDate> manualOpenTradeDate() {
        LocalDate today = LocalDate.now(clock.withZone(TimeZones.KST));
        try {
            Optional<LocalDate> tradeDate = Stream.of(today, today.plusDays(1))
                    .filter(date -> decide(new TradingBatchStep(Kind.OPEN_PLACE, date), Trigger.MANUAL) instanceof Decision.Run).findFirst();
            if (tradeDate.isEmpty()) alert("[개장 접수 불가] 개장 창 밖 또는 휴장 — 시각 " + clock.instant());
            return tradeDate;
        } catch (RuntimeException e) {
            report("개장 세션 조회 실패 — 수동 실행 (" + today + ")", e);
            return Optional.empty();
        }
    }

    private void placeManually(TradingBatchStep step, Decision.Run run) throws InterruptedException {
        boolean acquired = schedulerLockService.tryRunJob(step.kind().job().lockName(), lockTtl(step),
                () -> warnAndPlace(step, Trigger.MANUAL, run));
        // 자동 접수가 성공하면 락이 TTL까지 남는다 — 응답 뒤에 다른 실행이 락을 잡은 경우라 여기서 알리지 않으면 아무 일도 없었던 것을 모른다
        if (!acquired) {
            alert("[" + label(step) + " 접수 불가] 이미 실행 중이거나 앞선 실행의 락이 남아 있음(주문 내역 확인) — 거래일 " + step.tradeDate());
        }
    }

    // ── 접수 실행(락 안) — 반환: 정상 완료 여부. false면 락을 바로 푼다(같은 거래일 재실행은 이미 접수된 leg를 다시 만들지 않는다) ──

    // 접수 도중 끊긴 뒤의 재실행 — 이미 접수된 몫은 다시 내지 않지만, 접수 결과를 모르는 주문(SUBMITTING)이 남아 있을 수 있어 관리자 확인을 요청한다
    private boolean warnAndPlace(TradingBatchStep step, Trigger trigger, Decision.Run run) throws InterruptedException {
        if (run.warnInterrupted()) alert("[재개 경고] " + label(step) + " 접수 도중 중단 — 이중 접수 확인 필요 (거래일 " + step.tradeDate() + ")");
        return place(step, trigger);
    }

    private boolean place(TradingBatchStep step, Trigger trigger) throws InterruptedException {
        boolean manual = trigger == Trigger.MANUAL;
        // 잡 이름은 리터럴로 둔다 — SchedulerNotifier가 매매 잡 알림을 이름으로 거른다(SchedulerNotifierTradingJobsTest)
        if (step.kind() == Kind.OPEN_PLACE) {
            boolean completed = manual ? runBatch("장 개시 스케쥴러 수동", step, trigger) : runBatch("장 개시 스케쥴러", step, trigger);
            if (completed && !manual) heartbeatPort.pingOpen(); // 실패·인터럽트 시 미발송 — dead-man's switch가 실패도 감지
            return completed;
        }
        boolean completed = manual ? runBatch("마감 매매 스케쥴러 수동", step, trigger) : runBatch("마감 매매 스케쥴러", step, trigger);
        if (!completed) return false;
        // 리포트할 게 없어 접수 단계에서 끝난 날(DONE)만 여기서 핑한다 — 그 밖의 날은 리포트 완료 핑이 대신한다
        if (findPhase(step).orElse(null) == TradingBatchPhase.DONE) heartbeatPort.pingClose();
        // 수동 실행 등으로 리포트 예약이 없을 수 있다 — 접수 뒤 예약 실패는 장 마감 알림까지 빠지므로 알린다
        else reserve(new TradingBatchStep(Kind.CLOSE_REPORT, step.tradeDate()), true);
        return true;
    }

    private boolean runBatch(String name, TradingBatchStep step, Trigger trigger) throws InterruptedException {
        boolean open = step.kind() == Kind.OPEN_PLACE;
        return jobRunner.run(name,
                () -> contextFactory.buildAll(open
                        ? strategyPort.findAllActive(userProfilePort.findActiveUserIds())
                        : closeBatchStrategies(step.tradeDate())),
                contexts -> {
                    if (!stillRunnable(step, trigger)) return;
                    if (open) useCase.placeOpen(contexts, step.tradeDate());
                    else useCase.executeBatchNow(contexts, step.tradeDate());
                });
    }

    // 락·컨텍스트를 준비하는 사이 창이 지났거나 다른 실행이 끝냈을 수 있다 — 실행 직전에 다시 판정한다. false면 할 일이 없다(정상)
    private boolean stillRunnable(TradingBatchStep step, Trigger trigger) {
        Decision decision = decideOrReport(step, trigger);
        if (decision instanceof Decision.Run) return true;
        if (decision instanceof Decision.Skip skip) {
            log.info("{} 배치 건너뜀 — 거래일 {}: {}", label(step), step.tradeDate(), skip.reason());
            return false;
        }
        if (decision instanceof Decision.Missed missed) alert(missedAlert(step, trigger, missed));
        String reason = step.kind() == Kind.CLOSE_PLACE ? "마감 접수 창 경과: "
                : decision == null ? "개장 세션 조회 실패: "
                : decision instanceof Decision.Reserve ? "개장 배치 개장 시각 전: " : "개장 배치 거래일 또는 시각 경과: ";
        throw new IllegalStateException(reason + step.tradeDate());
    }

    // 마감 배치 대상 = ACTIVE + 정지·보관됐지만 당일 접수 주문이 있는 전략(체결 리포트 전용) — 중복은 ACTIVE 우선
    private List<Strategy> closeBatchStrategies(LocalDate tradeDate) {
        // 활성 사용자 id는 root 원본에서 한 번만 구해 두 조회에 같이 쓴다
        List<UUID> activeUserIds = userProfilePort.findActiveUserIds();
        List<Strategy> active = strategyPort.findAllActive(activeUserIds);
        Set<UUID> activeIds = active.stream().map(Strategy::id).collect(Collectors.toSet());
        return Stream.concat(active.stream(),
                        strategyPort.findNotActiveWithReportableOrders(tradeDate, activeUserIds).stream()
                                .filter(s -> !activeIds.contains(s.id())))
                .toList();
    }

    // ── 마감 리포트 ──

    // 리포트가 끝나지 않은 채 그 거래일 KST 자정을 넘긴 경우(CLOSE_REPORT 창 밖, DONE 아님) — 접수 주문이 있는 전략은 매시 재시도가 이어받지만 그동안 주문이 멈추므로 1회 알린다.
    // 결과 불명 주문만 남은 전략은 주문번호를 정정해야 재시도 대상이 된다. 프로세스당 1회(재기동 뒤 한 번 더 올 수 있다)
    private void alertUnreportedPastDay(LocalDate tradeDate) {
        try {
            if (cutoffAlerted.contains(tradeDate)) return;
            TradingBatchPhase phase = batchRunPort.findPhase(TradingBatchJob.CLOSE, tradeDate).orElse(null);
            if (phase == null || phase == TradingBatchPhase.DONE) return; // 휴장일·배치가 돌지 않은 날은 행이 없다
            cutoffAlerted.add(tradeDate);
            alert("[마감 리포트 미반영] " + tradeDate + " 마감 리포트가 끝나지 않은 채 거래일이 지났습니다 — 접수 주문이 있는 전략은 매시 정각 5분에 자동으로 다시 리포트하고, 끝날 때까지 주문과 투자금 변경을 막습니다. 접수 결과 불명 주문은 증권사 확인 후 정정이 필요합니다");
        } catch (Exception e) {
            report("지난 거래일 리포트 상태 확인 실패 (거래일 " + tradeDate + ")", e);
        }
    }

    // 끝나지 않은 마감 리포트 재시도 — 오늘 몫(DONE 아님: 확정 종가 보류·전략별 실패·접수 중단)과 지난 거래일 미리포트를 다음 배치 전에 원장에 반영하려고 매시 한 번 예약한다
    private synchronized void retryDeferredReport(LocalDate today) {
        try {
            if (!isReportUnfinished(today) && batchRunPort.findUnreportedBefore(today).isEmpty()) return;
            if (reportRetry != null && !reportRetry.isDone()) return;
            log.info("끝나지 않은 마감 리포트 재시도 예약 — 기준일 {}", today);
            scheduleReportRetry(today, clock.instant());
        } catch (Exception e) {
            report("마감 리포트 재시도 예약 실패 (거래일 " + today + ")", e);
        }
    }

    private boolean isReportUnfinished(LocalDate today) {
        var session = marketCalendarPort.findSession(today);
        return session.isPresent() && !clock.instant().isBefore(session.get().closeAt().plus(REPORT_RETRY_AFTER))
                && batchRunPort.findPhase(TradingBatchJob.CLOSE, today).orElse(null) != TradingBatchPhase.DONE;
    }

    // 재시도는 락을 인수하지 않는다(takeOver 금지) — 다른 실행이 락을 쥐고 있으면 다음 매시 보정이 다시 시도하므로 알림 없이 넘긴다
    private synchronized void scheduleReportRetry(LocalDate tradeDate, Instant at) {
        reportRetry = taskScheduler.schedule(() -> serially("마감 리포트 재시도", tradeDate, () -> {
            if (!runReportLocked(false, tradeDate, ReportRun.RETRY)) {
                log.warn("마감 리포트 재시도 락 획득 실패 — 다음 매시 보정에 맡김 (거래일 {})", tradeDate);
            }
        }), at);
    }

    // 리포트는 판정표로 멱등이라 끝나면 락을 바로 푼다 — TTL까지 쥐면 10분 뒤 재조회·매시 보정 재시도가 막힌다
    private boolean runReportLocked(boolean takeOver, LocalDate tradeDate, ReportRun run) throws InterruptedException {
        try {
            return takeOver
                    ? schedulerLockService.takeOver(REPORT_LOCK, CLOSE_LOCK_TTL, () -> runReport(tradeDate, run))
                    : schedulerLockService.tryRun(REPORT_LOCK, CLOSE_LOCK_TTL, () -> runReport(tradeDate, run));
        } finally {
            schedulerLockService.release(REPORT_LOCK); // 다른 owner 락이면 locked_by 조건으로 무시된다
        }
    }

    // CLOSE_REPORT 실행 — 판정표가 Run이면 리포트, 거래일이 지났으면 관리자 알림, 그 밖(휴장·완료·리포트 시각 전)은 넘긴다
    private void runReport(LocalDate tradeDate, ReportRun run) throws InterruptedException {
        TradingBatchStep step = new TradingBatchStep(Kind.CLOSE_REPORT, tradeDate);
        boolean placementMissed = false; // 마감 접수가 끝나지 않은 날 — 이미 접수된 주문만 리포트한다
        reportUnreportedPastDays(tradeDate); // 지난 날 체결이 먼저 원장에 들어가야 이 거래일을 리포트할 수 있다
        switch (decide(step, Trigger.AUTOMATIC)) {
            case Decision.Missed missed -> {
                alert(missed.alert());
                return;
            }
            case Decision.Run decision -> placementMissed = decision.warnInterrupted();
            // 그냥 넘기면 매시 보정(+40분)까지 리포트가 밀린다
            case Decision.Reserve reserve when run == ReportRun.SCHEDULED -> {
                rebook(step, reserve);
                return;
            }
            default -> {
                return;
            }
        }
        if (placementMissed) {
            placementMissedDays.add(tradeDate);
            alert("[마감 접수 미완료] 거래일 " + tradeDate + " — 마감 접수가 끝나지 않아 이미 접수된 주문만 리포트합니다. 미접수 전략은 수동 확인 필요");
        }
        boolean scheduled = run == ReportRun.SCHEDULED;
        Set<StrategyTicker> deferred = new TreeSet<>();
        SchedulerJobRunner.Action<BatchContext> report =
                contexts -> deferred.addAll(useCase.reportClose(contexts, tradeDate, scheduled, !scheduled));
        boolean completed = scheduled
                ? jobRunner.run("마감 리포트", () -> contextFactory.buildAll(closeBatchStrategies(tradeDate)), report)
                : jobRunner.run("마감 리포트 재개", () -> contextFactory.buildAll(closeBatchStrategies(tradeDate)), report);
        // 예약 리포트에서 확정 종가가 빠졌거나 실패한 종목은 10분 뒤 1회 다시 리포트한다(그때도 없으면 보류 알림 후 매시 보정)
        if (scheduled && !deferred.isEmpty()) scheduleReportRetry(tradeDate, clock.instant().plus(CLOSE_RETRY_DELAY));
        if (completed && !placementMissed) heartbeatPort.pingClose(); // 실패·인터럽트·접수 미완료 시 미발송 — dead-man's switch가 실패도 감지
    }

    // 지난 거래일 미리포트 전략만 오래된 날부터 다시 리포트한다 — 그 전략은 계획에서 빠져 있어 뒤 거래일 체결과 순서가 섞이지 않는다.
    // 그날의 배치 단계는 보지 않는다(전략별 실패로 DONE이 남았거나 마감 접수 전에 끊긴 날도 대상).
    // 넘긴 전략만 끝나도 그날은 DONE이 된다 — 지난 날은 단계가 아니라 주문·마커로 판정하므로, 결과 불명 주문은 번호를 정정하면 다시 잡힌다
    private void reportUnreportedPastDays(LocalDate tradeDate) throws InterruptedException {
        Map<LocalDate, Set<UUID>> strategyIdsByDay = batchRunPort.findUnreportedBefore(tradeDate).stream()
                .collect(Collectors.groupingBy(UnreportedDay::tradeDate, TreeMap::new,
                        Collectors.mapping(UnreportedDay::strategyId, Collectors.toSet())));
        for (var day : strategyIdsByDay.entrySet()) {
            List<Strategy> targets = closeBatchStrategies(day.getKey()).stream()
                    .filter(s -> day.getValue().contains(s.id())).toList();
            log.warn("지난 거래일 {} 마감 리포트 재시도 — 미리포트 {}, 대상 {}건", day.getKey(), day.getValue(), targets.size());
            if (targets.isEmpty()) continue; // 비활성 사용자의 전략뿐 — 배치 대상이 아니다
            jobRunner.run("마감 리포트 재개", () -> contextFactory.buildAll(targets),
                    contexts -> useCase.reportClose(contexts, day.getKey(), false, true));
        }
    }

    // ── 하트비트 슬롯 — healthchecks.io 체크는 cron이라 슬롯 "뒤"에 온 핑만 그날 몫으로 센다(슬롯 전 핑은 00:30에 DOWN이 났다 — 2026-11-26 추수감사절) ──

    // 휴장일(다음 거래일 세션 없음)과 이미 DONE인 거래일(DST 개장 22:30에 대상 없음 등으로 바로 끝난 날, 수동 실행)을 대신 핑한다
    // 개장을 기다리는 정상 배치(비DST 23:30)는 완료 핑에 맡긴다(실패를 덮지 않음). 세션 조회 실패(캘린더 미적재)는 핑을 생략해 알림으로 드러낸다
    @Scheduled(cron = OPEN_HEARTBEAT_CRON, zone = TimeZones.KST_ID)
    public void pingOpenHeartbeatSlot() {
        try {
            LocalDate tradeDate = LocalDate.now(clock.withZone(TimeZones.KST)).plusDays(1);
            if (isHolidayOrDone(TradingBatchJob.OPEN, tradeDate)) heartbeatPort.pingOpen();
        } catch (RuntimeException e) {
            log.warn("개장 하트비트 판정 실패 — 핑 생략: {}", e.getMessage());
        }
    }

    // 휴장일과 조기 마감일(02:30대 핑 뒤에도 04:30을 기대)에 대신 핑한다. 정상 거래일은 배치 완료 핑이 이 시각 이후(비DST 05:30)에 온다
    @Scheduled(cron = CLOSE_HEARTBEAT_CRON, zone = TimeZones.KST_ID)
    public void pingCloseHeartbeatSlot() {
        try {
            LocalDate today = LocalDate.now(clock.withZone(TimeZones.KST));
            if (isHolidayOrDone(TradingBatchJob.CLOSE, today) && !placementMissedDays.contains(today)) heartbeatPort.pingClose();
        } catch (RuntimeException e) {
            log.warn("마감 하트비트 판정 실패 — 핑 생략: {}", e.getMessage());
        }
    }

    private boolean isHolidayOrDone(TradingBatchJob job, LocalDate tradeDate) {
        return marketCalendarPort.findSession(tradeDate).isEmpty()
                || batchRunPort.findPhase(job, tradeDate).orElse(null) == TradingBatchPhase.DONE;
    }

    // ── 공용 ──

    private Decision decide(TradingBatchStep step, Trigger trigger) {
        return step.decide(marketCalendarPort.findSession(step.tradeDate()), findPhase(step), clock.instant(), trigger);
    }

    // 판정 입력을 읽지 못하면 관리자 알림 후 null
    private Decision decideOrReport(TradingBatchStep step, Trigger trigger) {
        try {
            return decide(step, trigger);
        } catch (Exception e) {
            report(step.kind() == Kind.OPEN_PLACE ? "개장 세션 조회 실패 — " + step.tradeDate()
                    : "마감 세션 조회 실패 (거래일 " + step.tradeDate() + ")", e);
            return null;
        }
    }

    // 예약 발화·실행 직전 판정이 창을 놓쳤을 때의 문구 — 자동 마감의 표 문구("[재개 불가]")는 기동 재개용이다
    private String missedAlert(TradingBatchStep step, Trigger trigger, Decision.Missed missed) {
        return trigger == Trigger.AUTOMATIC && step.kind() == Kind.CLOSE_PLACE ? step.outsideCloseWindowAlert(clock.instant()) : missed.alert();
    }

    private Optional<TradingBatchPhase> findPhase(TradingBatchStep step) {
        return batchRunPort.findPhase(step.kind().job(), step.tradeDate());
    }

    private static Duration lockTtl(TradingBatchStep step) {
        return step.kind() == Kind.OPEN_PLACE ? OPEN_LOCK_TTL : CLOSE_LOCK_TTL;
    }

    // 알림·로그에 쓰는 단계 이름
    private static String label(TradingBatchStep step) {
        return switch (step.kind()) {
            case OPEN_PLACE -> "개장";
            case CLOSE_PLACE -> "마감";
            case CLOSE_REPORT -> "마감 리포트";
        };
    }

    private void alert(String message) {
        report(message, new IllegalStateException(message));
    }

    private void report(String message, Exception e) {
        log.error(message, e);
        notifyAdmin(new IllegalStateException(message, e));
    }

    // 알림 실패가 다음 단계를 막지 않게
    private void notifyAdmin(Exception e) {
        try {
            errorReportPort.reportError(e);
        } catch (Exception notificationFailure) {
            log.error("관리자 알림 실패", notificationFailure);
        }
    }
}
