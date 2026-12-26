package com.kista.tradingcore.trading.adapter.in.schedule;

import com.kista.shared.platform.scheduling.SchedulerJobRunner;
import com.kista.shared.platform.scheduling.SchedulerLockService;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.trading.application.service.TradingExecutionFacade;
import com.kista.tradingcore.trading.application.port.output.HeartbeatPort;
import com.kista.tradingcore.trading.application.port.output.StrategyPort;
import com.kista.tradingcore.trading.application.port.output.TradingUserProfilePort;
import com.kista.tradingcore.trading.application.port.output.TradingErrorReportPort;
import com.kista.tradingcore.trading.application.port.output.TradingBatchRunPort;
import com.kista.tradingcore.trading.domain.model.TradingBatchJob;
import com.kista.tradingcore.trading.domain.model.TradingBatchPhase;
import com.kista.tradingcore.trading.domain.model.TradingBatchStep;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import com.kista.shared.platform.role.ConditionalOnWorkerRole;
import org.springframework.modulith.NamedInterface;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ScheduledFuture;
import java.util.stream.Stream;

// 미 정규장 개장 시 order 전량 생성 + INFINITE 지정가 매도 선접수 + 예수금 부족 사용자 알람
// 개장 단계(TradingBatchStep OPEN_PLACE)는 cron이 아니라 거래일마다 실제 개장 시각(us_market_sessions.open_at)에 TaskScheduler로 1회 예약된다(06 T3)
// 예약은 기동 재개(TradingBatchResumer)와 매시 05분 reconcile이 오늘·내일분을 등록한다(메모리 예약이라 재기동마다 재등록)
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnWorkerRole // web role(kista-api)에서는 미등록 — 운영 DB·텔레그램 중복 실행 방지
@NamedInterface("api")
public class TradingOpenScheduler {
    private static final Duration LOCK_TTL = Duration.ofHours(2); // 개장 배치 락 보유시간

    static final String HEARTBEAT_SLOT_CRON = "0 35 22 * * MON-FRI"; // healthchecks.io 개장 체크 슬롯(22:30) 5분 뒤 — 시계 오차에도 슬롯 전으로 세지 않게

    private final TradingExecutionFacade useCase;
    private final StrategyPort strategyPort;
    private final TradingUserProfilePort userProfilePort; // 활성 사용자 id — 전략 조회 필터
    private final SchedulerLockService schedulerLockService;
    private final BatchContextFactory contextFactory;
    private final SchedulerJobRunner jobRunner;
    private final HeartbeatPort heartbeatPort; // dead-man's switch 핑
    private final TradingCloseScheduler closeScheduler;
    private final TradingBatchSerialExecutor serialExecutor;
    private final Clock clock;
    private final MarketCalendarPort marketCalendarPort;
    private final TradingErrorReportPort errorReportPort;
    private final TradingBatchRunPort batchRunPort; // 개장 배치 체크포인트 — 판정표 입력, 하트비트 슬롯이 완료(DONE)를 확인
    private final TaskScheduler taskScheduler;
    private final Map<LocalDate, Reservation> reservations = new HashMap<>(); // 거래일별 개장(OPEN_PLACE) 메모리 예약

    private record Reservation(Instant openAt, ScheduledFuture<?> future) {}

    // 예약 누락·개장 시각 변경 보정 — 매시 오늘·내일 예약을 다시 맞춘다(창이 지났으면 조용히 건너뜀)
    // 실패는 로그만 — 같은 :05에 마감 reconcile이 같은 세션 조회 실패를 이미 알린다(TradingCloseScheduler#registerReport와 같은 규칙)
    @Scheduled(cron = "0 5 * * * *", zone = TimeZones.KST_ID)
    public void reconcile() {
        LocalDate today = LocalDate.now(clock.withZone(TimeZones.KST));
        register(today, false);
        register(today.plusDays(1), false);
    }

    // 기동 재개 경로 — 예약 실패를 관리자에게 알린다
    TradingBatchStep.Decision register(LocalDate tradeDate) {
        return register(tradeDate, true);
    }

    // 개장 시각 전이면 예약한다 — 같은 거래일을 여러 번 불러도 콜백은 하나만 등록한다
    // 반환: 판정표 결과(재개기가 Run이면 바로 재개한다). 실패는 alertOnFail이면 관리자 알림, 아니면 로그만 남기고 null
    private synchronized TradingBatchStep.Decision register(LocalDate tradeDate, boolean alertOnFail) {
        try {
            TradingBatchStep.Decision decision = openStep(tradeDate, TradingBatchStep.Trigger.AUTOMATIC);
            Instant openAt = decision instanceof TradingBatchStep.Decision.Reserve reserve ? reserve.fireAt() : null;
            Reservation existing = reservations.get(tradeDate);
            if (existing != null) {
                // 같은 시각이거나 이미 발화(실행 중 포함)한 예약은 건드리지 않는다 — 실행 중 취소·재등록하면 이중 실행된다
                if (existing.openAt().equals(openAt) || existing.future().isDone()
                        || !clock.instant().isBefore(existing.openAt())) return decision;
                // 캘린더 갱신으로 개장 시각이 바뀌었거나 휴장·완료가 됐으면 기존 예약을 취소하고 다시 등록한다
                existing.future().cancel(false);
                reservations.remove(tradeDate);
                log.warn("개장 예약 변경 — 거래일 {}: {} → {}", tradeDate, existing.openAt(), openAt);
            }
            if (openAt == null) return decision;
            book(tradeDate, openAt);
            reservations.entrySet().removeIf(entry -> entry.getKey().isBefore(tradeDate) && entry.getValue().future().isDone());
            return decision;
        } catch (Exception e) {
            if (alertOnFail) report("개장 예약 실패 (거래일 " + tradeDate + ")", e);
            else log.warn("개장 예약 실패 (거래일 {}): {}", tradeDate, e.getMessage());
            return null;
        }
    }

    private synchronized void book(LocalDate tradeDate, Instant openAt) {
        ScheduledFuture<?> future = taskScheduler.schedule(() -> scheduledCallback(tradeDate), openAt);
        if (future == null) throw new IllegalStateException("개장 예약이 등록되지 않았습니다: " + tradeDate);
        reservations.put(tradeDate, new Reservation(openAt, future));
    }

    // 개장 예약 발화 — 다음 거래일 마감 예약을 먼저 등록하고(옛 22:00 cron이 하던 일) 판정표대로 실행한다
    private void scheduledCallback(LocalDate tradeDate) {
        try {
            closeScheduler.schedule(tradeDate);
            serialExecutor.run(() -> {
                TradingBatchStep.Decision decision = openStepOrReport(tradeDate);
                if (decision == null) return;
                switch (decision) {
                    // 락을 못 잡았는데 아직 DONE이 아니면 알린다 — 다른 실행이 락을 쥔 채 끝내지 못하면 자동 개장이 조용히 빠진다(실패한 실행의 락은 바로 풀린다)
                    case TradingBatchStep.Decision.Run _ -> {
                        if (!schedulerLockService.tryRunJob(TradingBatchJob.OPEN.lockName(), LOCK_TTL, () -> runLocked(tradeDate))
                                && batchRunPort.findPhase(TradingBatchJob.OPEN, tradeDate).orElse(null) != TradingBatchPhase.DONE) {
                            alert("[개장 예약 누락] 락 획득 실패 — 거래일 " + tradeDate);
                        }
                    }
                    case TradingBatchStep.Decision.Missed missed -> alert(missed.alert());
                    // 예약이 벽시계보다 조금 일찍 발화했으면 그 시각에 다시 예약한다 — 최소 1초 뒤(즉시 재발화 반복 방지)
                    case TradingBatchStep.Decision.Reserve reserve -> {
                        Instant minAt = clock.instant().plusSeconds(1);
                        book(tradeDate, reserve.fireAt().isBefore(minAt) ? minAt : reserve.fireAt());
                    }
                    case TradingBatchStep.Decision.Skip skip -> log.info("개장 배치 건너뜀 — 거래일 {}: {}", tradeDate, skip.reason());
                }
            });
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            report("개장 예약 실행 인터럽트 (거래일 " + tradeDate + ")", e);
        } catch (Exception e) {
            report("개장 예약 실행 실패 (거래일 " + tradeDate + ")", e);
        }
    }

    // 수동 트리거 — 지금 개장 창(개장 ~ 마감 30분 전) 안인 거래일만 즉시 실행한다(판정표 MANUAL OPEN_PLACE, 체크포인트는 보지 않음)
    // 창은 오늘·내일 거래일 중 하나에만 열린다(저녁 개장 뒤 = 내일, 자정 뒤 = 오늘). 둘 다 아니면 실행하지 않고 관리자에게 알린다
    // 판정은 락을 잡기 전에 한다 — 락 안에서 거절하면 정상 종료로 남아 락이 TTL까지 유지되고, 그 뒤 자동 개장이 락을 못 잡는다
    public void runNow() throws InterruptedException {
        serialExecutor.run(() -> {
            Optional<LocalDate> tradeDate = manualTradeDate();
            if (tradeDate.isEmpty()) return;
            boolean acquired = schedulerLockService.tryRunJob(TradingBatchJob.OPEN.lockName(), LOCK_TTL, () ->
                    jobRunner.run("장 개시 스케쥴러 수동",
                            () -> contextFactory.buildAll(strategyPort.findAllActive(userProfilePort.findActiveUserIds())),
                            contexts -> useCase.placeOpen(contexts, tradeDate.get())));
            // 자동 개장이 성공하면 락이 TTL까지 남는다 — 응답은 이미 202라 여기서 알리지 않으면 아무 일도 없었던 것을 모른다
            if (!acquired) alert("[개장 접수 불가] 이미 실행 중이거나 앞선 실행의 락이 남아 있음(주문 내역 확인) — 거래일 " + tradeDate.get());
        });
    }

    // 지금 개장 창이 열린 거래일 — 없거나 세션을 읽지 못하면 관리자에게 알리고 empty
    private Optional<LocalDate> manualTradeDate() {
        LocalDate today = LocalDate.now(clock.withZone(TimeZones.KST));
        try {
            Optional<LocalDate> tradeDate = Stream.of(today, today.plusDays(1))
                    .filter(date -> manualOpenStep(date) instanceof TradingBatchStep.Decision.Run).findFirst();
            if (tradeDate.isEmpty()) alert("[개장 수동 실행 불가] 개장 창 밖 또는 휴장 — 시각 " + clock.instant());
            return tradeDate;
        } catch (RuntimeException e) {
            report("개장 세션 조회 실패 — 수동 실행 (" + today + ")", e);
            return Optional.empty();
        }
    }

    // 수동은 체크포인트를 보지 않으므로 읽지 않는다
    private TradingBatchStep.Decision manualOpenStep(LocalDate tradeDate) {
        return new TradingBatchStep(TradingBatchStep.Kind.OPEN_PLACE, tradeDate).decide(
                marketCalendarPort.findSession(tradeDate), Optional.empty(), clock.instant(), TradingBatchStep.Trigger.MANUAL);
    }

    // 재기동 재개 — 이전 프로세스 락을 인수해 개장 배치 재실행 (AT_OPEN slot 멱등, 개장 뒤라 즉시 접수)
    public void resume(LocalDate tradeDate) throws InterruptedException {
        serialExecutor.run(() -> schedulerLockService.takeOverJob(TradingBatchJob.OPEN.lockName(), LOCK_TTL, () -> runLocked(tradeDate)));
    }

    // 반환: 정상 완료 여부 — 실패면 락을 바로 풀어 수동 재실행을 막지 않는다(재기동 재개와 같은 재실행 — 이미 접수된 leg는 다시 만들지 않는다)
    private boolean runLocked(LocalDate tradeDate) throws InterruptedException {
        // PRIVACY 기준표 장전 점검은 TradingService가 계획 직전에 공용 가드(PrivacyBaseGuard)로 수행한다
        // 대상 전략은 개장 시각에 확정한다(06 D1 — 옛 22:00 확정에서 옮김)
        boolean completed = jobRunner.run("장 개시 스케쥴러",
                () -> contextFactory.buildAll(strategyPort.findAllActive(userProfilePort.findActiveUserIds())),
                contexts -> {
                    // 락을 잡는 사이 창이 지났거나 다른 실행이 끝냈을 수 있다 — 실행 직전에 다시 판정한다
                    TradingBatchStep.Decision decision = openStepOrReport(tradeDate);
                    if (decision == null) throw new IllegalStateException("개장 세션 조회 실패: " + tradeDate);
                    switch (decision) {
                        case TradingBatchStep.Decision.Run _ -> useCase.placeOpen(contexts, tradeDate);
                        case TradingBatchStep.Decision.Skip skip -> log.info("개장 배치 건너뜀 — 거래일 {}: {}", tradeDate, skip.reason());
                        case TradingBatchStep.Decision.Missed missed -> {
                            alert(missed.alert());
                            throw new IllegalStateException("개장 배치 거래일 또는 시각 경과: " + tradeDate);
                        }
                        case TradingBatchStep.Decision.Reserve _ ->
                                throw new IllegalStateException("개장 배치 개장 시각 전: " + tradeDate);
                    }
                });
        if (completed) heartbeatPort.pingOpen(); // 실패·인터럽트 시 미발송 — dead-man's switch가 실패도 감지
        return completed;
    }

    // healthchecks.io 개장 체크는 cron(월~금 22:30 KST, grace 2h)이라 22:30 슬롯 "뒤"에 온 핑만 그날 몫으로 센다 — 슬롯 전 핑은 00:30에 DOWN이 났다(2026-11-26 추수감사절)
    // 그래서 슬롯 뒤 22:35에 휴장일(다음 거래일 세션 없음)과, 이미 DONE인 거래일(DST 개장 22:30에 대상 없음 등으로 바로 끝난 날, 수동 실행)을 대신 핑한다
    // 개장을 기다리는 정상 배치(비DST 23:30)는 아직 DONE이 아니라 건너뛰고 완료 핑에 맡긴다(실패를 덮지 않음). 세션 조회 실패(캘린더 미적재)는 핑을 생략해 알림으로 드러낸다
    // 마감 체크의 휴장일 몫은 TradingCloseScheduler#pingHeartbeatSlot(04:35)이 보낸다
    @Scheduled(cron = HEARTBEAT_SLOT_CRON, zone = TimeZones.KST_ID)
    public void pingHeartbeatSlot() {
        try {
            LocalDate tradeDate = LocalDate.now(clock.withZone(TimeZones.KST)).plusDays(1);
            boolean noBatchPending = marketCalendarPort.findSession(tradeDate).isEmpty()
                    || batchRunPort.findPhase(TradingBatchJob.OPEN, tradeDate).orElse(null) == TradingBatchPhase.DONE;
            if (noBatchPending) heartbeatPort.pingOpen();
        } catch (RuntimeException e) {
            log.warn("개장 하트비트 판정 실패 — 핑 생략: {}", e.getMessage());
        }
    }

    // 판정표의 OPEN_PLACE 판정 — 세션·체크포인트·현재 시각만 본다
    private TradingBatchStep.Decision openStep(LocalDate tradeDate, TradingBatchStep.Trigger trigger) {
        return new TradingBatchStep(TradingBatchStep.Kind.OPEN_PLACE, tradeDate).decide(
                marketCalendarPort.findSession(tradeDate), batchRunPort.findPhase(TradingBatchJob.OPEN, tradeDate),
                clock.instant(), trigger);
    }

    // 세션 조회 실패는 옛 canRun 문구로 관리자 알림 후 null
    private TradingBatchStep.Decision openStepOrReport(LocalDate tradeDate) {
        try {
            return openStep(tradeDate, TradingBatchStep.Trigger.AUTOMATIC);
        } catch (Exception e) {
            report("개장 세션 조회 실패 — " + tradeDate, e);
            return null;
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
