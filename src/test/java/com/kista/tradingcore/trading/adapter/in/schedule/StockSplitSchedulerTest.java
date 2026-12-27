package com.kista.tradingcore.trading.adapter.in.schedule;

import com.kista.shared.platform.role.ConditionalOnWorkerRole;
import com.kista.shared.platform.scheduling.SchedulerLockService;
import com.kista.tradingcore.trading.application.service.StockSplitDetector;
import com.kista.tradingcore.trading.application.service.support.TradingErrorReporter;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class StockSplitSchedulerTest {

    // UTC로는 전날 — KST 날짜를 쓰는지 본다
    private static final Clock KST_MORNING = Clock.fixed(Instant.parse("2026-11-12T15:30:00Z"), ZoneOffset.UTC);
    private static final LocalDate TODAY = LocalDate.of(2026, 11, 13);

    private final StockSplitDetector detector = mock(StockSplitDetector.class);
    private final SchedulerLockService lock = mock(SchedulerLockService.class);
    private final TradingErrorReporter reporter = mock(TradingErrorReporter.class);
    private final StockSplitScheduler scheduler = new StockSplitScheduler(detector, lock, reporter, KST_MORNING);

    private void lockAcquired() throws InterruptedException {
        when(lock.tryRun(eq("stock-split-check"), eq(Duration.ofMinutes(30)), any())).thenAnswer(call -> {
            call.<SchedulerLockService.LockedTask>getArgument(2).run();
            return true;
        });
    }

    @Test
    void 하루_세_번_KST로_worker에서만_돈다() throws NoSuchMethodException {
        Scheduled scheduled = StockSplitScheduler.class.getMethod("run").getAnnotation(Scheduled.class);

        assertThat(scheduled.cron()).isEqualTo("0 30 9,14,19 * * *");
        assertThat(scheduled.zone()).isEqualTo("Asia/Seoul");
        assertThat(StockSplitScheduler.class).hasAnnotation(ConditionalOnWorkerRole.class);
    }

    @Test
    void 락을_잡으면_오늘_KST_날짜로_점검한다() throws InterruptedException {
        lockAcquired();

        scheduler.run();

        verify(detector).detect(TODAY);
        verifyNoInteractions(reporter);
    }

    @Test
    void 락을_못_잡으면_점검하지_않는다() throws InterruptedException {
        scheduler.run();

        verifyNoInteractions(detector, reporter);
    }

    @Test
    void 점검이_실패하면_관리자에게_알리고_예외를_밖으로_던지지_않는다() throws InterruptedException {
        lockAcquired();
        doThrow(new IllegalStateException("db down")).when(detector).detect(TODAY);

        scheduler.run();

        verify(reporter).reportError(argThat(e -> e.getMessage().contains("주식분할 공시 점검 실패") && e.getMessage().contains("db down")));
    }
}
