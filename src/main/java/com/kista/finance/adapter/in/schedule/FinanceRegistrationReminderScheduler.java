package com.kista.finance.adapter.in.schedule;

import com.kista.platform.scheduling.SchedulerLockService;
import com.kista.platform.time.TimeZones;
import com.kista.finance.application.service.FinanceRegistrationReminderNotifier;
import lombok.RequiredArgsConstructor;
import com.kista.platform.role.ConditionalOnWorkerRole;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.YearMonth;

// 매월 마지막 날 21시(KST)에 이번 달 가계부 등록이 없는 사용자에게 알림
@Component
@RequiredArgsConstructor
@ConditionalOnWorkerRole
class FinanceRegistrationReminderScheduler {

    private final FinanceRegistrationReminderNotifier notifier;
    private final SchedulerLockService schedulerLockService;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    @Scheduled(cron = "0 0 21 L * *", zone = TimeZones.KST_ID)
    void run() throws InterruptedException {
        schedulerLockService.tryRun("finance-registration-reminder", Duration.ofMinutes(30),
                () -> notifier.notifyUsersWithoutThisMonthRegistration(YearMonth.now(clock)));
    }
}
