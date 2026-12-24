package com.kista.tradingcore.calendar.adapter.in.schedule;

import com.kista.shared.platform.scheduling.SchedulerJobRunner;
import com.kista.shared.platform.scheduling.SchedulerLockService;
import com.kista.shared.platform.time.TimeZones;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import com.kista.shared.platform.role.ConditionalOnWorkerRole;
import com.kista.tradingcore.calendar.application.service.MarketCalendarRefreshService;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

@Slf4j
@Component
@RequiredArgsConstructor
@ConditionalOnWorkerRole // web role(kista-api)에서는 미등록 — 운영 DB·텔레그램 중복 실행 방지
public class MarketCalendarRefreshScheduler {

    private final MarketCalendarRefreshService refreshService; // 적재 여부 판정과 조회·저장
    private final SchedulerJobRunner jobRunner;
    private final SchedulerLockService schedulerLockService;
    private final Clock clock; // 현재 시각 기준 — 테스트에서 Clock.fixed 주입

    // 앱 기동 시 기존 연도와 향후 3년의 누락된 캘린더 자동 적재
    @EventListener(ApplicationReadyEvent.class)
    @Order(Ordered.HIGHEST_PRECEDENCE) // 매매 배치 기동 재개(TradingBatchScheduler)보다 먼저 세션을 적재 — 동기 실행
    public void onStartup() throws InterruptedException {
        // 실패면 락을 바로 풀어 재기동·수동 재시도를 막지 않는다(tryRunJob)
        schedulerLockService.tryRunJob("market-calendar-startup", Duration.ofHours(1), () -> {
            int year = LocalDate.now(clock).getYear();
            if (refreshService.allYearsPresent(year, 3)) {
                // 적재할 데이터 없음 — jobRunner 알림 자체를 생략해 매 기동마다 텔레그램 오는 것 방지
                log.debug("캘린더 {}~{} 이미 적재됨 — 기동 시 초기 적재 스킵", year, year + 2);
                return true;
            }
            // 기동 중단 방지 — jobRunner가 오류 처리 및 알림 담당
            return jobRunner.run("기동 시 캘린더 초기 적재", () -> refreshService.refreshMissingYears(year, 3));
        });
    }

    // 매년 1월 1일 00:00 KST — 당해 연도 포함 향후 3년치 적재
    @Scheduled(cron = "0 0 0 1 1 *", zone = TimeZones.KST_ID)
    public void refreshForNewYear() throws InterruptedException {
        schedulerLockService.tryRunJob("market-calendar-yearly", Duration.ofHours(1), this::refreshForNewYearLocked);
    }

    private boolean refreshForNewYearLocked() {
        int year = LocalDate.now(clock).getYear();
        return jobRunner.run("연간 캘린더 갱신 스케쥴러", () -> refreshService.refreshYears(year, 3));
    }

    // 매일 12:00 KST — 이번 달과 다음 달을 다시 받는다. 임시 휴장·조기 마감은 며칠 전에 공지되므로(국장·기상 등)
    // 월초 한 번만 받으면 다음 달 1일까지 세션 표가 개장으로 남는다. 개장·마감·리포트 예약이 이 표를 읽고,
    // 매시 :05 예약 보정이 바뀐 시각을 취소·재등록한다. 12:00은 개장·마감 배치와 겹치지 않는 시각이다
    @Scheduled(cron = "0 0 12 * * *", zone = TimeZones.KST_ID)
    public void refreshCurrentAndNextMonth() throws InterruptedException {
        schedulerLockService.tryRunJob("market-calendar-daily", Duration.ofMinutes(30), this::refreshCurrentAndNextMonthLocked);
    }

    private boolean refreshCurrentAndNextMonthLocked() {
        YearMonth thisMonth = YearMonth.now(clock);
        return jobRunner.run("일간 캘린더 갱신 스케쥴러", () -> refreshService.refreshMonths(List.of(thisMonth, thisMonth.plusMonths(1))));
    }
}
