package com.kista.api.benchmark.adapter.in.schedule;

import com.kista.shared.platform.scheduling.SchedulerJobRunner;
import com.kista.shared.platform.scheduling.SchedulerLockService;
import com.kista.shared.platform.time.TimeZones;
import com.kista.api.benchmark.application.service.HousingBenchmarkService;
import lombok.RequiredArgsConstructor;
import com.kista.shared.platform.role.ConditionalOnWorkerRole;
import org.springframework.modulith.NamedInterface;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;

// 매주 토요일 KST 08:10 KB Land 주간 아파트 매매가격지수 수집 및 저장 (5분위 배치와 10분 stagger).
// KB Land는 과거 기준일 값(지역명 포함)을 사후 보정할 수 있어 매번 20년 전체를 다시 받는다 — 최근 구간만 받고
// 월 1회 풀 리프레시를 따로 두면 보정이 최대 한 달 늦고 진입점·락이 두 벌이 된다(약 2.6만 행 upsert, 1,000행씩).
@Component
@RequiredArgsConstructor
@ConditionalOnWorkerRole
@NamedInterface("api")
public class KbLandPriceIndexScheduler {

    private static final String LOCK_NAME = "kbland-price-index";
    private static final String LABEL = "KB Land 주간 아파트 매매가격지수 수집 스케쥴러";
    private static final int YEARS = 20;

    private final HousingBenchmarkService housingBenchmarkService;
    private final SchedulerJobRunner jobRunner;
    private final SchedulerLockService schedulerLockService;

    @Scheduled(cron = "0 10 8 * * SAT", zone = TimeZones.KST_ID) // 매주 토요일 08:10 KST
    public void run() throws InterruptedException {
        trigger(LABEL);
    }

    // 수동 트리거 — 크론 대기 없이 즉시 실행. run()과 락 이름을 공유해 크론과 동시 실행되지 않음.
    // 락에 막히면 관리자에게 건너뜀을 알린다
    public void runNow() throws InterruptedException {
        String label = LABEL + " 수동";
        if (!trigger(label)) jobRunner.skipped(label);
    }

    private boolean trigger(String label) throws InterruptedException {
        return schedulerLockService.tryRunJob(LOCK_NAME, Duration.ofMinutes(30),
                () -> jobRunner.run(label, () -> housingBenchmarkService.fetchWeeklyIndex(YEARS)));
    }
}
