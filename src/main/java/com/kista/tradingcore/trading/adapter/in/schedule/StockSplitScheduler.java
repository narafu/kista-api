package com.kista.tradingcore.trading.adapter.in.schedule;

import com.kista.shared.platform.role.ConditionalOnWorkerRole;
import com.kista.shared.platform.scheduling.SchedulerLockService;
import com.kista.shared.platform.time.TimeZones;
import com.kista.tradingcore.trading.application.service.StockSplitDetector;
import com.kista.tradingcore.trading.application.service.support.TradingErrorReporter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;

// 주식분할 공시 점검 — 예정된 분할을 등록하고 관리자에게 알린다. 19:30 실행은 개장 전 마지막 점검이라 시세 비교와 반영 재촉도 한다
@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnWorkerRole // 시세 보정이 worker 메모리에 있고, web에서 돌면 알림이 중복된다
public class StockSplitScheduler {

    static final String LOCK_NAME = "stock-split-check";
    private static final Duration LOCK_TTL = Duration.ofMinutes(30);

    private final StockSplitDetector detector;
    private final SchedulerLockService schedulerLockService;
    private final TradingErrorReporter errorReporter; // 점검 전체 실패만 — 종목별 실패는 detector가 알린다
    private final Clock clock;

    @Scheduled(cron = "0 30 9,14,19 * * *", zone = TimeZones.KST_ID) // 매일 09:30·14:30·19:30 KST — 주말에도 월요일 분할을 미리 찾는다
    public void run() throws InterruptedException {
        schedulerLockService.tryRun(LOCK_NAME, LOCK_TTL, this::check);
    }

    private void check() {
        LocalDate today = LocalDate.now(clock.withZone(TimeZones.KST));
        try {
            detector.detect(today);
            log.info("주식분할 공시 점검 완료 — {}", today);
        } catch (RuntimeException e) {
            log.error("주식분할 공시 점검 실패 — {}", today, e);
            errorReporter.reportError(new IllegalStateException("[주식분할 공시 점검 실패] " + today + ": " + e.getMessage(), e));
        }
    }
}
