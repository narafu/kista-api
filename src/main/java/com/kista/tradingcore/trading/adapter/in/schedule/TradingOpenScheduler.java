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
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import com.kista.shared.platform.role.ConditionalOnWorkerRole;
import org.springframework.modulith.NamedInterface;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZonedDateTime;

// 미 정규장 개장 시 order 전량 생성 + INFINITE 지정가 매도 선접수 + 예수금 부족 사용자 알람
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnWorkerRole // web role(kista-api)에서는 미등록 — 운영 DB·텔레그램 중복 실행 방지
@NamedInterface("api")
public class TradingOpenScheduler {
    private static final Duration LOCK_TTL = Duration.ofHours(2); // 개장 배치 락 보유시간

    static final LocalTime CRON_TIME = LocalTime.of(22, 0); // cron 발화 시각 — 아래 @Scheduled cron(22:00)과 같아야 한다(TradingBatchResumer 참조)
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
    private final TradingBatchRunPort batchRunPort; // 개장 배치 체크포인트 — 하트비트 슬롯이 조기 반환 완료(DONE)를 확인

    @Scheduled(cron = "0 0 22 * * MON-FRI", zone = TimeZones.KST_ID) // 월~금 22:00 KST — DST 개장 30분 전, 비DST는 waitUntilMarketOpen 90분 대기
    public void run() throws InterruptedException {
        LocalDate tradeDate = LocalDate.now(clock.withZone(TimeZones.KST)).plusDays(1);
        closeScheduler.schedule(tradeDate);
        serialExecutor.run(() -> {
            if (canRun(tradeDate)) schedulerLockService.tryRunJob(TradingBatchJob.OPEN.lockName(), LOCK_TTL, () -> runLocked(tradeDate));
        });
    }

    // 수동 트리거 — 개장 대기 없이 즉시 실행
    public void runNow() throws InterruptedException {
        serialExecutor.run(() -> schedulerLockService.tryRunJob(TradingBatchJob.OPEN.lockName(), LOCK_TTL, () ->
                jobRunner.run("장 개시 스케쥴러 수동",
                        () -> contextFactory.buildAll(strategyPort.findAllActive(userProfilePort.findActiveUserIds())),
                        useCase::placeOpenOrdersNow)));
    }

    // 재기동 재개 — 이전 프로세스 락을 인수해 개장 배치 재실행 (AT_OPEN slot 멱등, 이미 개장했으면 즉시 접수)
    public void resume() throws InterruptedException {
        ZonedDateTime now = ZonedDateTime.now(clock.withZone(TimeZones.KST));
        LocalDate tradeDate = now.toLocalTime().isBefore(LocalTime.of(4, 30)) ? now.toLocalDate() : now.toLocalDate().plusDays(1);
        serialExecutor.run(() -> {
            if (canRun(tradeDate)) schedulerLockService.takeOverJob(TradingBatchJob.OPEN.lockName(), LOCK_TTL, () -> runLocked(tradeDate));
        });
    }

    // 반환: 정상 완료 여부 — 실패면 락을 바로 풀어 수동 재실행을 막지 않는다(재기동 재개와 같은 재실행 — 이미 접수된 leg는 다시 만들지 않는다)
    private boolean runLocked(LocalDate tradeDate) throws InterruptedException {
        // PRIVACY 기준표 장전 점검은 TradingService가 계획 직전에 공용 가드(PrivacyBaseGuard)로 수행한다
        boolean completed = jobRunner.run("장 개시 스케쥴러",
                () -> contextFactory.buildAll(strategyPort.findAllActive(userProfilePort.findActiveUserIds())),
                contexts -> {
                    if (!canRun(tradeDate)) throw new IllegalStateException("개장 배치 거래일 또는 시각 경과: " + tradeDate);
                    useCase.placeOpenOrders(contexts);
                });
        if (completed) heartbeatPort.pingOpen(); // 실패·인터럽트 시 미발송 — dead-man's switch가 실패도 감지
        return completed;
    }

    // healthchecks.io 개장 체크는 cron(월~금 22:30 KST, grace 2h)이라 22:30 슬롯 "뒤"에 온 핑만 그날 몫으로 센다 — 22:00 핑은 슬롯 전이라 00:30에 DOWN이 났다(2026-11-26 추수감사절)
    // 그래서 슬롯 뒤 22:35에 휴장일(다음 거래일 세션 없음)과, 개장 대기 전에 조기 반환해 22:00대에 DONE·핑을 마친 거래일(대상 전략 없음 등)을 대신 핑한다
    // 개장을 기다리는 정상 배치는 아직 DONE이 아니라 건너뛰고 완료 핑에 맡긴다(실패를 덮지 않음). 세션 조회 실패(캘린더 미적재)는 핑을 생략해 알림으로 드러낸다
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

    private boolean canRun(LocalDate tradeDate) {
        try {
            var session = marketCalendarPort.findSession(tradeDate);
            if (session.isEmpty()) return false;
            ZonedDateTime now = ZonedDateTime.now(clock.withZone(TimeZones.KST));
            LocalDate serviceTradeDate = now.toLocalTime().isBefore(LocalTime.of(4, 30))
                    ? now.toLocalDate() : now.toLocalDate().plusDays(1);
            if (tradeDate.equals(serviceTradeDate)
                    && now.toInstant().isBefore(session.get().closeAt().minus(TradingCloseScheduler.ORDER_MARGIN))) return true;
            errorReportPort.reportError(new IllegalStateException("[개장 재개 누락] 거래일 또는 시각 경과 — " + tradeDate));
        } catch (Exception e) {
            errorReportPort.reportError(new IllegalStateException("개장 세션 조회 실패 — " + tradeDate, e));
        }
        return false;
    }
}
