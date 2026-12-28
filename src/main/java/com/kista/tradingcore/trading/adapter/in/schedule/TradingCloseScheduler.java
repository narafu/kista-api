package com.kista.tradingcore.trading.adapter.in.schedule;

import com.kista.shared.platform.scheduling.SchedulerJobRunner;
import com.kista.shared.platform.scheduling.SchedulerLockService;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.trading.application.service.TradingExecutionFacade;
import com.kista.tradingcore.trading.application.port.output.HeartbeatPort;
import com.kista.tradingcore.trading.application.port.output.StrategyPort;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.trading.application.port.output.TradingBatchRunPort;
import com.kista.tradingcore.trading.application.port.output.TradingErrorReportPort;
import com.kista.tradingcore.trading.domain.model.TradingBatchJob;
import com.kista.tradingcore.trading.domain.model.TradingBatchPhase;
import com.kista.tradingcore.trading.domain.model.TradingBatchStep;
import com.kista.tradingcore.trading.domain.model.UnreportedDay;
import com.kista.shared.kernel.StrategyTicker;
import com.kista.tradingcore.trading.domain.model.Strategy;
import com.kista.tradingcore.trading.domain.model.BatchContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import com.kista.shared.platform.role.ConditionalOnWorkerRole;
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
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnWorkerRole // web role(kista-api)에서는 미등록 — 운영 DB·텔레그램 중복 실행 방지
@NamedInterface("api")
public class TradingCloseScheduler {

    private final TradingExecutionFacade useCase;
    private final StrategyPort strategyPort;        // ACTIVE 전략 목록 조회
    private final TradingUserProfilePort userProfilePort; // 활성 사용자 id — 전략 조회 필터
    private final SchedulerLockService schedulerLockService;
    private final BatchContextFactory contextFactory;
    private final SchedulerJobRunner jobRunner;
    private final HeartbeatPort heartbeatPort; // dead-man's switch 핑
    private final TradingErrorReportPort errorReportPort; // 수동 트리거 거부 관리자 알림
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입
    private final MarketCalendarPort marketCalendarPort;
    private final TradingBatchRunPort batchRunPort;
    private final TaskScheduler taskScheduler;
    private final TradingBatchSerialExecutor serialExecutor;
    private final Map<LocalDate, Reservation> reservations = new HashMap<>(); // 거래일별 접수(CLOSE_PLACE) 메모리 예약 — 재기동 시 TradingBatchResumer·reconcile이 재등록
    private final Map<LocalDate, Reservation> reportReservations = new HashMap<>(); // 거래일별 리포트(CLOSE_REPORT) 메모리 예약 — 재등록 경로는 접수 예약과 같다
    // ponytail: 접수가 끝나지 않은 날 — 리포트가 DONE을 남겨도 하트비트 슬롯이 핑하지 않게 한다. 메모리라 조기 마감일 리포트~04:35 사이 재기동이면 잊는다(관리자 알림은 이미 갔다)
    private final Set<LocalDate> placementMissedDays = ConcurrentHashMap.newKeySet();
    private final Set<LocalDate> cutoffAlerted = ConcurrentHashMap.newKeySet(); // 리포트 미반영 거래일 알림을 프로세스당 1회로
    private ScheduledFuture<?> reportRetry; // 보류된 마감 리포트 재시도 1회분 — 끝나기 전 매시 보정이 겹쳐 예약하지 않게

    private static final Duration LOCK_TTL = Duration.ofHours(3); // 마감 배치 락 보유시간
    static final String REPORT_LOCK = TradingBatchJob.CLOSE.lockName() + "-report"; // 리포트 전용 락 — 접수 락은 성공 후 TTL까지 유지돼 같은 이름이면 리포트가 3시간 막힌다
    static final Duration ORDER_MARGIN = Duration.ofMinutes(30);     // 실제 마감 30분 전 접수
    static final Duration PLACEMENT_MARGIN = Duration.ofMinutes(10); // 실제 마감 10분 전까지만 접수
    private static final Duration EARLY_FIRE_TOLERANCE = Duration.ofMinutes(1); // 예약 지연은 단조 시계라 벽시계보다 조금 일찍 발화할 수 있음
    private static final Duration AUTOMATIC_WINDOW = ORDER_MARGIN.plus(EARLY_FIRE_TOLERANCE); // 자동 실행 접수 창 시작
    private static final Duration MANUAL_WINDOW = Duration.ofMinutes(90);       // 수동 마감 허용 시작 — 기존 비DST 04:30(마감 90분 전)과 같은 폭
    static final Duration REPORT_RETRY_AFTER = Duration.ofMinutes(40); // 리포트(마감 +20분)와 확정 종가 재조회(+10분)가 끝난 뒤에만 보류 리포트를 재시도
    static final String HEARTBEAT_SLOT_CRON = "0 35 4 * * TUE-SAT"; // healthchecks.io 마감 체크 슬롯(04:30) 5분 뒤 — 시계 오차에도 슬롯 전으로 세지 않게
    static final Duration CLOSE_RETRY_DELAY = Duration.ofMinutes(10);  // 예약 리포트에서 확정 종가가 빠진 종목을 다시 리포트하기까지 대기

    // 리포트 실행 경로 — 예약된 첫 실행만 장 마감 알림을 보내고, 보류 종목은 알리는 대신 재조회를 예약한다
    private enum ReportRun { SCHEDULED, RETRY }

    private record Reservation(Instant orderAt, ScheduledFuture<?> future) {}

    // 정시 개장 및 기동 복구가 같은 거래일을 예약해도 콜백은 하나만 등록한다 — 예약 시각이 이미 지났으면 관리자 알림
    void schedule(LocalDate tradeDate) {
        register(tradeDate, true);
        registerReport(tradeDate, false); // 세션 조회 실패는 register가 이미 알린다
    }

    // 예약 누락·마감 시각 변경 보정 — 매시 오늘·내일 예약을 다시 맞춘다(이미 지난 예약 시각은 조용히 건너뜀)
    @Scheduled(cron = "0 5 * * * *", zone = TimeZones.KST_ID)
    public void reconcile() {
        LocalDate today = LocalDate.now(clock.withZone(TimeZones.KST));
        register(today, false);
        register(today.plusDays(1), false);
        registerReport(today, false);
        registerReport(today.plusDays(1), false);
        alertUnreportedPastDay(today.minusDays(1)); // 재시도가 그날을 DONE으로 바꾸기 전에 확인한다
        retryDeferredReport(today);
    }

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
    // 결과 불명 주문의 정정을 기다리는 날만 남았으면 다시 리포트할 게 없어 예약하지 않는다
    private synchronized void retryDeferredReport(LocalDate today) {
        try {
            if (!isReportUnfinished(today) && batchRunPort.findUnreportedBefore(today).stream().noneMatch(UnreportedDay::reportable)) return;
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

    private synchronized void scheduleReportRetry(LocalDate tradeDate, Instant at) {
        reportRetry = taskScheduler.schedule(() -> reportRetryCallback(tradeDate), at);
    }

    // 재시도는 락을 인수하지 않는다(takeOver 금지) — 다른 실행이 락을 쥐고 있으면 다음 매시 보정이 다시 시도하므로 알림 없이 넘긴다
    private void reportRetryCallback(LocalDate tradeDate) {
        try {
            serialExecutor.run(() -> {
                if (!runReportLocked(false, tradeDate, ReportRun.RETRY)) {
                    log.warn("마감 리포트 재시도 락 획득 실패 — 다음 매시 보정에 맡김 (거래일 {})", tradeDate);
                }
            });
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            report("마감 리포트 재시도 인터럽트 (거래일 " + tradeDate + ")", e);
        } catch (Exception e) {
            report("마감 리포트 재시도 실패 (거래일 " + tradeDate + ")", e);
        }
    }

    // healthchecks.io 마감 체크는 cron(화~토 04:30 KST)이라 그 시각에 배치가 없는 날 핑이 끊긴다 — 휴장일(예약 없음)과 조기 마감일(02:30대 핑 뒤에도 04:30을 기대)에 대신 보낸다
    // 슬롯 "뒤"에 온 핑만 그날 몫으로 세므로 시계 오차에도 슬롯 전으로 세지 않게 5분 뒤(04:35)에 보낸다(TradingOpenScheduler#pingHeartbeatSlot과 같은 이유)
    // 정상 거래일은 배치 완료 핑이 이 시각 이후(비DST 05:30)에 오므로 여기서는 건너뛰고, 세션 조회 실패(캘린더 미적재)도 핑을 보내지 않아 알림으로 드러낸다
    @Scheduled(cron = HEARTBEAT_SLOT_CRON, zone = TimeZones.KST_ID)
    public void pingHeartbeatSlot() {
        try {
            LocalDate today = LocalDate.now(clock.withZone(TimeZones.KST));
            boolean noBatchPending = marketCalendarPort.findSession(today).isEmpty()
                    || batchRunPort.findPhase(TradingBatchJob.CLOSE, today).orElse(null) == TradingBatchPhase.DONE
                            && !placementMissedDays.contains(today);
            if (noBatchPending) heartbeatPort.pingClose();
        } catch (RuntimeException e) {
            log.warn("마감 하트비트 판정 실패 — 핑 생략: {}", e.getMessage());
        }
    }

    private synchronized void register(LocalDate tradeDate, boolean alertIfPast) {
        try {
            var session = marketCalendarPort.findSession(tradeDate);
            Reservation existing = reservations.get(tradeDate);
            Instant orderAt = session.map(s -> s.closeAt().minus(ORDER_MARGIN)).orElse(null);
            if (existing != null) {
                // 같은 시각이거나 이미 발화(실행 중 포함)한 예약은 건드리지 않는다 — 실행 중 취소·재등록하면 이중 실행된다
                if (existing.orderAt().equals(orderAt) || existing.future().isDone()
                        || !clock.instant().isBefore(existing.orderAt())) return;
                // 캘린더 갱신으로 마감 시각이 바뀌었거나 휴장이 됐으면 기존 예약을 취소하고 다시 등록한다
                existing.future().cancel(false);
                reservations.remove(tradeDate);
                log.warn("마감 예약 변경 — 거래일 {}: {} → {}", tradeDate, existing.orderAt(), orderAt);
            }
            if (orderAt == null) return; // 휴장 — 체크포인트 조회 불필요
            TradingBatchPhase phase = batchRunPort.findPhase(TradingBatchJob.CLOSE, tradeDate).orElse(null);
            // 접수가 끝났으면(PLACED·DONE) 접수 예약은 필요 없다 — 리포트는 registerReport가 맡는다
            if (isPlacementFinished(phase)) return;
            if (!clock.instant().isBefore(orderAt)) {
                if (alertIfPast) alert("[마감 예약 누락] 예약 시각 경과 — 거래일 " + tradeDate);
                return;
            }
            ScheduledFuture<?> future = taskScheduler.schedule(() -> scheduledCallback(tradeDate), orderAt);
            if (future == null) throw new IllegalStateException("마감 예약이 등록되지 않았습니다: " + tradeDate);
            reservations.put(tradeDate, new Reservation(orderAt, future));
            reservations.entrySet().removeIf(entry -> entry.getKey().isBefore(tradeDate) && entry.getValue().future().isDone());
        } catch (Exception e) {
            report("마감 예약 실패 (거래일 " + tradeDate + ")", e);
        }
    }

    // 리포트 예약 — 판정표(TradingBatchStep CLOSE_REPORT)가 Reserve를 돌려줄 때만 마감 +20분에 등록한다. 창 안·밖 실행은 재시도·재개 경로가 맡는다
    // 반환: 리포트 시각 전이고 예약이 걸려 있으면 true. 실패는 alertOnFail이면 관리자 알림 — 매시 보정은 같은 세션 조회 실패를 접수 예약(register)이 이미 알리므로 로그만
    private synchronized boolean registerReport(LocalDate tradeDate, boolean alertOnFail) {
        try {
            var decision = reportStep(tradeDate);
            Instant reportAt = decision instanceof TradingBatchStep.Decision.Reserve reserve ? reserve.fireAt() : null;
            Reservation existing = reportReservations.get(tradeDate);
            if (existing != null) {
                // 같은 시각이거나 이미 발화(실행 중 포함)한 예약은 건드리지 않는다
                if (existing.orderAt().equals(reportAt)) return true;
                if (existing.future().isDone() || !clock.instant().isBefore(existing.orderAt())) return false;
                existing.future().cancel(false);
                reportReservations.remove(tradeDate);
                log.warn("마감 리포트 예약 변경 — 거래일 {}: {} → {}", tradeDate, existing.orderAt(), reportAt);
            }
            if (reportAt == null) return false;
            bookReport(tradeDate, reportAt);
            reportReservations.entrySet().removeIf(entry -> entry.getKey().isBefore(tradeDate) && entry.getValue().future().isDone());
            return true;
        } catch (Exception e) {
            if (alertOnFail) report("마감 리포트 예약 실패 (거래일 " + tradeDate + ")", e);
            else log.warn("마감 리포트 예약 실패 (거래일 {}): {}", tradeDate, e.getMessage());
            return false;
        }
    }

    private synchronized void bookReport(LocalDate tradeDate, Instant reportAt) {
        ScheduledFuture<?> future = taskScheduler.schedule(() -> reportCallback(tradeDate), reportAt);
        if (future == null) throw new IllegalStateException("마감 리포트 예약이 등록되지 않았습니다: " + tradeDate);
        reportReservations.put(tradeDate, new Reservation(reportAt, future));
    }

    // 재기동 재개용 — 리포트 시각(마감 +20분) 전이고 예약이 걸렸으면 true
    boolean reserveReportIfPending(LocalDate tradeDate) {
        return registerReport(tradeDate, true);
    }

    // 리포트 예약 발화 — 락을 못 잡으면(다른 실행 중) 매시 보정의 재시도가 이어받는다
    private void reportCallback(LocalDate tradeDate) {
        try {
            serialExecutor.run(() -> {
                if (!runReportLocked(false, tradeDate, ReportRun.SCHEDULED)) {
                    log.warn("마감 리포트 락 획득 실패 — 매시 보정 재시도에 맡김 (거래일 {})", tradeDate);
                }
            });
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            report("마감 리포트 실행 인터럽트 (거래일 " + tradeDate + ")", e);
        } catch (Exception e) {
            report("마감 리포트 실행 실패 (거래일 " + tradeDate + ")", e);
        }
    }

    private void scheduledCallback(LocalDate tradeDate) {
        try {
            serialExecutor.run(() -> {
                if (!schedulerLockService.tryRunJob(TradingBatchJob.CLOSE.lockName(), LOCK_TTL,
                        () -> runAutomatic(tradeDate))
                        // 수동 접수가 성공하면 락이 TTL까지 남는다 — 접수가 끝난 날은 누락이 아니다
                        && !isPlacementFinished(batchRunPort.findPhase(TradingBatchJob.CLOSE, tradeDate).orElse(null))) {
                    alert("[마감 예약 누락] 락 획득 실패 — 거래일 " + tradeDate);
                }
            });
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            report("마감 예약 실행 인터럽트 (거래일 " + tradeDate + ")", e);
        } catch (Exception e) {
            report("마감 예약 실행 실패 (거래일 " + tradeDate + ")", e);
        }
    }

    // 수동 트리거 — 즉시 접수, 리포트는 마감 +20분 예약이 한다
    public void runNow() throws InterruptedException {
        LocalDate tradeDate = LocalDate.now(clock.withZone(TimeZones.KST));
        if (!canPlace(tradeDate, MANUAL_WINDOW)) return;
        serialExecutor.run(() -> {
            if (!canPlace(tradeDate, MANUAL_WINDOW)) return;
            boolean acquired = schedulerLockService.tryRunJob(TradingBatchJob.CLOSE.lockName(), LOCK_TTL, () -> {
                if (!canPlace(tradeDate, MANUAL_WINDOW)) return false;
                // DONE 뒤 수동 재실행은 지금처럼 허용한다(06 12절 — 슬롯 멱등). 접수가 끝나 리포트를 기다리는 날(PLACED)에 다시 접수하면 STARTED가 PLACED를 덮어써, 재실행이 실패할 때 리포트가 빠진다
                TradingBatchPhase phase = batchRunPort.findPhase(TradingBatchJob.CLOSE, tradeDate).orElse(null);
                if (phase == TradingBatchPhase.PLACED) {
                    alert("[마감 접수 불가] 접수 완료 후 리포트 대기 중 — 거래일 " + tradeDate);
                    return true;
                }
                warnIfPlacingInterrupted(phase, tradeDate);
                return runBatch("마감 매매 스케쥴러 수동", tradeDate, MANUAL_WINDOW);
            });
            // 자동 접수가 성공하면 락이 TTL까지 남는다 — 응답은 이미 202라 여기서 알리지 않으면 아무 일도 없었던 것을 모른다
            if (!acquired) alert("[마감 접수 불가] 이미 실행 중이거나 앞선 실행의 락이 남아 있음(주문 내역 확인) — 거래일 " + tradeDate);
        });
    }

    // 재기동 재개 — 이전 프로세스 락을 인수해 마감 배치 전체 재실행 (slot 멱등 재계획, 남은 시간만 대기)
    public void resume() throws InterruptedException {
        LocalDate tradeDate = LocalDate.now(clock.withZone(TimeZones.KST));
        serialExecutor.run(() -> schedulerLockService.takeOverJob(TradingBatchJob.CLOSE.lockName(), LOCK_TTL,
                () -> runAutomatic(tradeDate)));
    }

    // 재기동 재개 — 접수 완료(PLACED) 이후 중단분: 리포트 시각 전이면 예약하고, 지났으면 이전 프로세스 락을 인수해 리포트 미완료 전략만 리포트
    public void resumeReport() throws InterruptedException {
        LocalDate tradeDate = LocalDate.now(clock.withZone(TimeZones.KST));
        if (reserveReportIfPending(tradeDate)) return;
        serialExecutor.run(() -> runReportLocked(true, tradeDate, ReportRun.RETRY));
    }

    // 리포트는 판정표로 멱등이라 끝나면 락을 바로 푼다 — TTL까지 쥐면 10분 뒤 재조회·매시 보정 재시도가 막힌다
    private boolean runReportLocked(boolean takeOver, LocalDate tradeDate, ReportRun run) throws InterruptedException {
        try {
            return takeOver
                    ? schedulerLockService.takeOver(REPORT_LOCK, LOCK_TTL, () -> runReport(tradeDate, run))
                    : schedulerLockService.tryRun(REPORT_LOCK, LOCK_TTL, () -> runReport(tradeDate, run));
        } finally {
            schedulerLockService.release(REPORT_LOCK); // 다른 owner 락이면 locked_by 조건으로 무시된다
        }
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

    // 접수까지 끝난 단계 — 남은 일은 리포트뿐이다
    private static boolean isPlacementFinished(TradingBatchPhase phase) {
        return phase == TradingBatchPhase.PLACED || phase == TradingBatchPhase.DONE;
    }

    // 반환: false면 실패(접수 창 밖·세션 조회 실패 포함)라 락을 바로 푼다 — 재기동 재개와 같은 재실행으로, 이미 접수된 leg는 다시 만들지 않는다
    private boolean runAutomatic(LocalDate tradeDate) throws InterruptedException {
        TradingBatchPhase phase = batchRunPort.findPhase(TradingBatchJob.CLOSE, tradeDate).orElse(null);
        // 접수가 끝났으면(수동 실행 등) 다시 접수하지 않는다 — 리포트는 마감 +20분 예약이 한다
        if (isPlacementFinished(phase)) return true;
        warnIfPlacingInterrupted(phase, tradeDate);
        if (!canPlace(tradeDate, AUTOMATIC_WINDOW)) return false;
        return runBatch("마감 매매 스케쥴러", tradeDate, AUTOMATIC_WINDOW);
    }

    // 접수 도중 끊긴 뒤의 재실행 — 이미 접수된 몫은 다시 내지 않지만, 접수 결과를 모르는 주문(SUBMITTING)이 남아 있을 수 있어 관리자 확인을 요청한다
    private void warnIfPlacingInterrupted(TradingBatchPhase phase, LocalDate tradeDate) {
        if (phase == TradingBatchPhase.PLACING) alert("[재개 경고] 마감 접수 도중 중단 — 이중 접수 확인 필요 (거래일 " + tradeDate + ")");
    }

    // 반환: 정상 완료 여부
    private boolean runBatch(String name, LocalDate tradeDate, Duration earliest) throws InterruptedException {
        boolean completed = jobRunner.run(name,
                () -> contextFactory.buildAll(closeBatchStrategies(tradeDate)),
                contexts -> {
                    if (!canPlace(tradeDate, earliest)) throw new IllegalStateException("마감 접수 창 경과: " + tradeDate);
                    useCase.executeBatchNow(contexts, tradeDate);
                });
        if (!completed) return false; // 실패·인터럽트 시 핑 미발송 — dead-man's switch가 실패도 감지
        // 리포트할 게 없어 접수 단계에서 끝난 날(DONE)만 여기서 핑한다 — 그 밖의 날은 리포트 완료 핑이 대신한다
        if (batchRunPort.findPhase(TradingBatchJob.CLOSE, tradeDate).orElse(null) == TradingBatchPhase.DONE) {
            heartbeatPort.pingClose();
            return true;
        }
        registerReport(tradeDate, true); // 수동 실행 등으로 리포트 예약이 없을 수 있다 — 접수 뒤 예약 실패는 장 마감 알림까지 빠지므로 알린다
        return true;
    }

    // CLOSE_REPORT 실행 — 판정표가 Run이면 리포트, 거래일이 지났으면 관리자 알림, 그 밖(휴장·완료·리포트 시각 전)은 넘긴다
    private void runReport(LocalDate tradeDate, ReportRun run) throws InterruptedException {
        boolean placementMissed = false; // 마감 접수가 끝나지 않은 날 — 이미 접수된 주문만 리포트한다
        reportUnreportedPastDays(tradeDate); // 지난 날 체결이 먼저 원장에 들어가야 이 거래일을 리포트할 수 있다
        switch (reportStep(tradeDate)) {
            case TradingBatchStep.Decision.Missed missed -> {
                alert(missed.alert());
                return;
            }
            case TradingBatchStep.Decision.Run decision -> placementMissed = decision.warnInterrupted();
            // 예약이 벽시계보다 조금 일찍 발화했으면(EARLY_FIRE_TOLERANCE와 같은 이유) 그 시각에 다시 예약한다 — 그냥 넘기면 매시 보정(+40분)까지 리포트가 밀린다
            case TradingBatchStep.Decision.Reserve reserve when run == ReportRun.SCHEDULED -> {
                // 최소 1초 뒤 — 예약기 시계와 판정 시계가 어긋나도 즉시 재발화가 반복되지 않게
                Instant minAt = clock.instant().plusSeconds(1);
                bookReport(tradeDate, reserve.fireAt().isBefore(minAt) ? minAt : reserve.fireAt());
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
        // 잡 이름은 리터럴로 둔다 — SchedulerNotifier가 매매 잡 알림을 이름으로 거른다(SchedulerNotifierTradingJobsTest)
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
    // 정정을 기다리는 날(reportable=false)은 리포트할 접수 주문이 없어 넘긴다 — 그 전략의 뒤 거래일은 reportClose가 미룬다(순서 보존)
    private void reportUnreportedPastDays(LocalDate tradeDate) throws InterruptedException {
        Map<LocalDate, Set<UUID>> strategyIdsByDay = batchRunPort.findUnreportedBefore(tradeDate).stream()
                .filter(UnreportedDay::reportable)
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

    // 판정표의 CLOSE_REPORT 판정 — 세션·체크포인트·현재 시각만 본다
    private TradingBatchStep.Decision reportStep(LocalDate tradeDate) {
        return new TradingBatchStep(TradingBatchStep.Kind.CLOSE_REPORT, tradeDate).decide(
                marketCalendarPort.findSession(tradeDate), batchRunPort.findPhase(TradingBatchJob.CLOSE, tradeDate),
                clock.instant(), TradingBatchStep.Trigger.AUTOMATIC);
    }

    // 접수 창: 마감 earliest 전 ~ 마감 10분 전, KST 당일 거래일만
    private boolean canPlace(LocalDate tradeDate, Duration earliest) {
        try {
            var session = marketCalendarPort.findSession(tradeDate);
            if (session.isEmpty()) return false;
            Instant now = clock.instant();
            if (!tradeDate.equals(LocalDate.now(clock.withZone(TimeZones.KST)))
                    || now.isBefore(session.get().closeAt().minus(earliest))
                    || !now.isBefore(session.get().closeAt().minus(PLACEMENT_MARGIN))) {
                alert("[마감 접수 불가] 접수 창 밖 또는 거래일 경과 — " + tradeDate + ", 시각 " + now);
                return false;
            }
            return true;
        } catch (Exception e) {
            report("마감 세션 조회 실패 (거래일 " + tradeDate + ")", e);
            return false;
        }
    }

    private void alert(String message) {
        report(message, new IllegalStateException(message));
    }

    private void report(String message, Exception e) {
        log.error(message, e);
        try {
            errorReportPort.reportError(new IllegalStateException(message, e));
        } catch (Exception notificationFailure) {
            log.error("관리자 알림 실패", notificationFailure);
        }
    }
}
