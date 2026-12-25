package com.kista.tradingcore.trading.adapter.in.schedule;

import com.kista.shared.platform.scheduling.SchedulerLockService;
import com.kista.tradingcore.calendar.application.port.output.MarketCalendarPort;
import com.kista.tradingcore.calendar.domain.model.MarketSessionTimes;
import com.kista.tradingcore.trading.application.service.PreOpenShortageWarningService;
import com.kista.tradingcore.trading.application.service.support.TradingErrorReporter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("PreOpenShortageWarningScheduler — 개장 전 부족 경고 스케쥴러")
class PreOpenShortageWarningSchedulerTest {

    // 2026-12-14(월) 20:00 KST = 11:00 UTC → 개장 배치와 같은 거래일 12-15
    static final Clock MON_20_KST = Clock.fixed(Instant.parse("2026-12-14T11:00:00Z"), ZoneOffset.UTC);
    static final LocalDate TRADE_DATE = LocalDate.of(2026, 12, 15);
    static final MarketSessionTimes SESSION = new MarketSessionTimes(Instant.parse("2026-12-15T14:30:00Z"), Instant.parse("2026-12-15T21:00:00Z"));

    @Mock PreOpenShortageWarningService warningService;
    @Mock MarketCalendarPort marketCalendarPort;
    @Mock SchedulerLockService schedulerLockService;
    @Mock TradingErrorReporter errorReporter;

    private PreOpenShortageWarningScheduler scheduler() {
        return new PreOpenShortageWarningScheduler(warningService, marketCalendarPort, schedulerLockService, errorReporter, MON_20_KST);
    }

    @Test
    @DisplayName("run은 내일(KST) 거래일로 락을 잡아 점검한다")
    void run_usesTomorrowKstAndLock() throws InterruptedException {
        when(schedulerLockService.tryRun(eq(PreOpenShortageWarningScheduler.LOCK_NAME), any(), any())).thenAnswer(inv -> {
            inv.<SchedulerLockService.LockedTask>getArgument(2).run();
            return true;
        });
        when(marketCalendarPort.findSession(TRADE_DATE)).thenReturn(Optional.of(SESSION));

        scheduler().run();

        verify(warningService).warn(TRADE_DATE);
    }

    @Test
    @DisplayName("다음 거래일이 휴장이면 점검하지 않는다")
    void warn_holiday_skips() {
        when(marketCalendarPort.findSession(TRADE_DATE)).thenReturn(Optional.empty());

        scheduler().warn(TRADE_DATE);

        verifyNoInteractions(warningService);
    }

    @Test
    @DisplayName("점검 전체가 실패하면 관리자에게 알리고 예외를 밖으로 던지지 않는다")
    void warn_failure_reportsToAdmin() {
        when(marketCalendarPort.findSession(TRADE_DATE)).thenReturn(Optional.of(SESSION));
        when(warningService.warn(TRADE_DATE)).thenThrow(new IllegalStateException("db down"));

        scheduler().warn(TRADE_DATE);

        verify(errorReporter).reportError(any());
    }
}
